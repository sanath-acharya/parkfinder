package com.parkpulse.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.dto.ErrorResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple application-level token-bucket rate limiter, keyed by client IP (the first
 * hop in {@code X-Forwarded-For} if present, else the socket remote address).
 * <p>
 * This is deliberately a coarse, single-instance-scoped limiter, not a distributed one:
 * with only a handful of app instances behind a load balancer, a shared/distributed
 * limiter (Redis-backed, or better, done at an API gateway) is the "correct" answer at
 * scale, but it adds real infrastructure and failure-mode complexity that isn't
 * justified for this assignment's scope. Each instance enforcing its own bucket still
 * protects the database/external API from a single bad client or bug, which is the
 * main goal here. See DESIGN.md for how this evolves at higher traffic.
 */
@Component
@Order(RateLimitFilter.ORDER)
public class RateLimitFilter extends OncePerRequestFilter {

    public static final int ORDER = SecurityHeadersFilter.ORDER + 1;
    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final Duration BUCKET_IDLE_EVICTION_AFTER = Duration.ofMinutes(10);

    private final ParkPulseProperties properties;
    private final ObjectMapper objectMapper;
    private final Counter rejectedCounter;
    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public RateLimitFilter(ParkPulseProperties properties, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.rejectedCounter = meterRegistry.counter("parkpulse.ratelimit.rejected");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Read config on every request rather than caching it at construction time, so
        // config-refresh-scoped property changes take effect without an app restart.
        ParkPulseProperties.RateLimitProperties config = properties.rateLimit();
        if (!config.enabled()) {
            chain.doFilter(request, response);
            return;
        }

        String clientKey = clientKey(request);
        TokenBucket bucket = buckets.computeIfAbsent(clientKey, key -> new TokenBucket(
                config.capacity(), config.refillTokens(), config.refillPeriodSeconds()));
        TokenBucket.ConsumeResult result = bucket.tryConsume();

        response.setHeader("X-RateLimit-Limit", String.valueOf(config.capacity()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(result.remainingTokens()));

        if (!result.allowed()) {
            rejectedCounter.increment();
            log.warn("Rate limit exceeded for client {}", clientKey);
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", String.valueOf(result.retryAfterSeconds()));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            var body = new ErrorResponse(Instant.now(), HttpStatus.TOO_MANY_REQUESTS.value(),
                    "RATE_LIMIT_EXCEEDED", "Too many requests, please try again later",
                    request.getRequestURI());
            objectMapper.writeValue(response.getWriter(), body);
            return;
        }

        chain.doFilter(request, response);
    }

    private String clientKey(HttpServletRequest request) {
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /**
     * Without this, a bucket is created per distinct client IP and never removed,
     * which is an unbounded memory leak for a long-running instance under churn
     * (e.g. many distinct residential IPs, or IPv6 addresses). Buckets idle for
     * {@link #BUCKET_IDLE_EVICTION_AFTER} are safe to drop — a new one is created
     * transparently (starting full) the next time that client makes a request.
     */
    @Scheduled(fixedRate = 5, timeUnit = java.util.concurrent.TimeUnit.MINUTES)
    void evictIdleBuckets() {
        Instant cutoff = Instant.now().minus(BUCKET_IDLE_EVICTION_AFTER);
        int sizeBefore = buckets.size();
        buckets.entrySet().removeIf(entry -> entry.getValue().lastAccessedAt().isBefore(cutoff));
        int evicted = sizeBefore - buckets.size();
        if (evicted > 0) {
            log.debug("Evicted {} idle rate-limit buckets ({} remaining)", evicted, buckets.size());
        }
    }

    /**
     * A classic token bucket: tokens refill continuously at {@code refillTokens} per
     * {@code refillPeriodSeconds}, capped at {@code capacity}; each request consumes one
     * token if available.
     */
    static final class TokenBucket {
        private final int capacity;
        private final double refillTokensPerNano;
        private double tokens;
        private long lastRefillNanos;
        private volatile Instant lastAccessedAt;

        TokenBucket(int capacity, int refillTokens, long refillPeriodSeconds) {
            this.capacity = capacity;
            this.tokens = capacity;
            this.refillTokensPerNano = refillTokens / (refillPeriodSeconds * 1_000_000_000.0);
            this.lastRefillNanos = System.nanoTime();
            this.lastAccessedAt = Instant.now();
        }

        synchronized ConsumeResult tryConsume() {
            lastAccessedAt = Instant.now();
            refill();
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return new ConsumeResult(true, (long) tokens, 0);
            }
            long retryAfterSeconds = Math.max(1, (long) Math.ceil((1.0 - tokens) / refillTokensPerNano / 1_000_000_000.0));
            return new ConsumeResult(false, 0, retryAfterSeconds);
        }

        private void refill() {
            long now = System.nanoTime();
            double elapsedNanos = now - lastRefillNanos;
            tokens = Math.min(capacity, tokens + elapsedNanos * refillTokensPerNano);
            lastRefillNanos = now;
        }

        Instant lastAccessedAt() {
            return lastAccessedAt;
        }

        record ConsumeResult(boolean allowed, long remainingTokens, long retryAfterSeconds) {}
    }
}
