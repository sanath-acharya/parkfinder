package com.parkpulse.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "parkpulse.carpark")
public record ParkPulseProperties(
        DatasetProperties dataset,
        AvailabilityProperties availability,
        FreshnessProperties freshness,
        SyncProperties sync,
        SearchProperties search
) {
    public record DatasetProperties(
            String url,
            String resourceId,
            int pageSize
    ) {}

    public record AvailabilityProperties(
            String url,
            int connectTimeoutSeconds,
            int readTimeoutSeconds,
            int maxRetries,
            long retryDelayMs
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
}
