package com.parkpulse.filter;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Structured access logging: one log line per request with method, path, status, and
 * duration, plus a Micrometer timer (tagged by path/status/method) for dashboards.
 * <p>
 * Ordered to run immediately after {@link CorrelationIdFilter} and wraps every other
 * filter and the controller, so the duration/status it records reflects the true
 * end-to-end handling time and final response status — including requests rejected by
 * {@link RateLimitFilter} further down the chain.
 */
@Component
@Order(RequestLoggingFilter.ORDER)
public class RequestLoggingFilter extends OncePerRequestFilter {

    public static final int ORDER = CorrelationIdFilter.ORDER + 1;
    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);
    private static final String METRIC_NAME = "parkpulse.http.request.duration";

    private final MeterRegistry meterRegistry;

    public RequestLoggingFilter(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            chain.doFilter(request, response);
        } finally {
            long durationNanos = sample.stop(Timer.builder(METRIC_NAME)
                    .tag("method", request.getMethod())
                    .tag("path", request.getRequestURI())
                    .tag("status", String.valueOf(response.getStatus()))
                    .register(meterRegistry));
            log.info("{} {} -> {} ({} ms)",
                    request.getMethod(), request.getRequestURI(), response.getStatus(),
                    durationNanos / 1_000_000);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Actuator polling (health checks, Prometheus scraping) would otherwise dominate
        // the access log with noise that carries no diagnostic value.
        return request.getRequestURI().startsWith("/actuator");
    }
}
