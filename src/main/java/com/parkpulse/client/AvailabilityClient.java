package com.parkpulse.client;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.external.AvailabilityApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestOperations;

import java.util.List;
import java.util.Optional;

/**
 * HTTP client for the data.gov.sg car park availability API.
 *
 * Handles:
 * - Transient network failures (retried with backoff)
 * - HTTP 429 rate-limiting (retried with backoff)
 * - HTTP 5xx server errors (retried)
 * - HTTP 4xx client errors (not retried — likely a configuration error)
 * - Malformed/empty responses (not retried)
 * - Timeout (retried once)
 */
@Component
public class AvailabilityClient {

    private static final Logger log = LoggerFactory.getLogger(AvailabilityClient.class);

    private final RestOperations restTemplate;
    private final ParkPulseProperties properties;

    public AvailabilityClient(RestOperations availabilityRestTemplate,
                               ParkPulseProperties properties) {
        this.restTemplate = availabilityRestTemplate;
        this.properties = properties;
    }

    /**
     * Fetches the full carpark availability snapshot.
     * The API returns a complete snapshot on every call (not a delta).
     *
     * @return Optional containing the response, or empty if all attempts failed
     */
    public Optional<AvailabilityApiResponse> fetchAvailability() {
        int maxRetries = properties.availability().maxRetries();
        long retryDelayMs = properties.availability().retryDelayMs();
        String url = properties.availability().url();

        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                log.debug("Fetching availability from {} (attempt {}/{})", url, attempt, maxRetries);
                AvailabilityApiResponse response = restTemplate.getForObject(url, AvailabilityApiResponse.class);

                if (response == null || response.items() == null || response.items().isEmpty()) {
                    log.warn("Availability API returned empty/null response on attempt {}", attempt);
                    // Do not retry empty responses — treat as transient data absence
                    return Optional.empty();
                }

                log.info("Availability API returned {} items", response.items().size());
                return Optional.of(response);

            } catch (HttpClientErrorException e) {
                if (e.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                    log.warn("Availability API rate-limited (429), attempt {}/{}", attempt, maxRetries);
                    sleepWithBackoff(retryDelayMs * attempt);
                } else {
                    // 4xx errors are not transient; log and give up immediately
                    log.error("Availability API returned client error {}: {}", e.getStatusCode(), e.getMessage());
                    return Optional.empty();
                }
            } catch (HttpServerErrorException e) {
                log.warn("Availability API server error {} on attempt {}/{}: {}",
                        e.getStatusCode(), attempt, maxRetries, e.getMessage());
                sleepWithBackoff(retryDelayMs * attempt);
            } catch (ResourceAccessException e) {
                log.warn("Availability API connection/timeout error on attempt {}/{}: {}",
                        attempt, maxRetries, e.getMessage());
                sleepWithBackoff(retryDelayMs * attempt);
            } catch (Exception e) {
                log.error("Unexpected error fetching availability on attempt {}/{}: {}",
                        attempt, maxRetries, e.getMessage(), e);
                return Optional.empty();
            }
        }

        log.error("Availability API failed after {} attempts", maxRetries);
        return Optional.empty();
    }

    /**
     * Extracts carpark data from the response.
     * The API wraps data in an items array; we take the first item.
     */
    public List<AvailabilityApiResponse.CarparkData> extractCarparkData(AvailabilityApiResponse response) {
        if (response.items() == null || response.items().isEmpty()) {
            return List.of();
        }
        var firstItem = response.items().getFirst();
        if (firstItem.carparkData() == null) {
            return List.of();
        }
        return firstItem.carparkData();
    }

    private void sleepWithBackoff(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
