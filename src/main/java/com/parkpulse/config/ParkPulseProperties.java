package com.parkpulse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "parkpulse.carpark")
public record ParkPulseProperties(
        DatasetProperties dataset,
        AvailabilityProperties availability,
        FreshnessProperties freshness,
        SyncProperties sync,
        SearchProperties search,
        CacheProperties cache,
        RateLimitProperties rateLimit
) {
    public record DatasetProperties(
            String url,
            String resourceId,
            int pageSize
    ) {}

    /**
     * HTTP client tuning for the availability sync. Retry attempts/backoff for this
     * call are configured separately (see {@code resilience4j.retry.instances.availabilityApi}
     * in application.yml) since resilience4j owns the retry/circuit-breaker policy.
     */
    public record AvailabilityProperties(
            String url,
            int connectTimeoutSeconds,
            int readTimeoutSeconds
    ) {}

    public record FreshnessProperties(
            int staleAfterMinutes
    ) {
        public Duration staleAfterDuration() {
            return Duration.ofMinutes(staleAfterMinutes);
        }
    }

    public record SyncProperties(
            String cron
    ) {}

    public record SearchProperties(
            int maxRadiusMeters,
            int maxResults,
            int defaultRadiusMeters,
            int defaultLimit
    ) {}

    /**
     * Cache-aside configuration for the nearby-search read path.
     * TTL is intentionally short: availability data is eventually consistent
     * and already carries its own observed-at/staleness signal.
     */
    public record CacheProperties(
            boolean enabled,
            long ttlSeconds,
            long lockWaitMillis
    ) {}

    /**
     * Simple application-level token-bucket rate limiting.
     * See DESIGN.md for how this evolves to gateway-level limiting at scale.
     */
    public record RateLimitProperties(
            boolean enabled,
            int capacity,
            int refillTokens,
            long refillPeriodSeconds
    ) {}
}
