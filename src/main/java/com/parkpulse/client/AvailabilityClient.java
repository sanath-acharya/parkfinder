package com.parkpulse.client;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.external.AvailabilityApiResponse;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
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
import java.util.function.Supplier;

/**
 * HTTP client for the data.gov.sg car park availability API.
 *
 * Resilience is provided by two composed resilience4j primitives (instance name
 * {@code availabilityApi}, configured in {@code application.yml}):
 * <ul>
 *   <li><b>Retry</b> — retries transient failures (server errors, connection/timeout
 *       errors, HTTP 429) with exponential backoff.</li>
 *   <li><b>CircuitBreaker</b> — wraps the retry so that once the external API has been
 *       failing consistently, subsequent calls fail fast (no network round-trip, no
 *       wasted retries) until the wait-duration-in-open-state elapses and a trial call
 *       is allowed through (half-open state).</li>
 * </ul>
 * Deliberately implemented via the resilience4j programmatic decorator API rather than
 * {@code @Retry}/{@code @CircuitBreaker} annotations: annotations only take effect
 * through a Spring AOP proxy, which makes unit testing (calling the client directly,
 * without booting a Spring context) impossible. Decorating a {@link Supplier} inline
 * gives the same production behaviour while remaining a plain, directly-testable object.
 * <p>
 * HTTP 4xx errors other than 429 are treated as non-transient (a client/config bug, not
 * an API outage) and neither retried nor counted against the circuit breaker.
 * <p>
 * This call is only ever invoked from the scheduled sync job (see
 * {@code AvailabilitySyncScheduler}) — never from the request path — so retries,
 * backoff, and circuit-breaker wait times never add latency to a user-facing request.
 */
@Component
public class AvailabilityClient {

    private static final Logger log = LoggerFactory.getLogger(AvailabilityClient.class);
    private static final String RESILIENCE_INSTANCE_NAME = "availabilityApi";
    private static final String LATENCY_METRIC_NAME = "parkpulse.availability.api.duration";

    private final RestOperations restTemplate;
    private final ParkPulseProperties properties;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;
    private final MeterRegistry meterRegistry;

    public AvailabilityClient(RestOperations availabilityRestTemplate,
                               ParkPulseProperties properties,
                               RetryRegistry retryRegistry,
                               CircuitBreakerRegistry circuitBreakerRegistry,
                               MeterRegistry meterRegistry) {
        this.restTemplate = availabilityRestTemplate;
        this.properties = properties;
        this.retry = retryRegistry.retry(RESILIENCE_INSTANCE_NAME);
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(RESILIENCE_INSTANCE_NAME);
        this.meterRegistry = meterRegistry;
    }

    /**
     * Fetches the full carpark availability snapshot.
     * The API returns a complete snapshot on every call (not a delta).
     *
     * @return Optional containing the response, or empty if unavailable (all retries
     *         exhausted, circuit breaker open, or a non-transient error)
     */
    public Optional<AvailabilityApiResponse> fetchAvailability() {
        String url = properties.availability().url();
        Timer.Sample sample = Timer.start(meterRegistry);
        boolean success = false;

        // CircuitBreaker wraps Retry: while CLOSED, each call is retried per policy and
        // the *final* outcome (after retries) is what counts towards the breaker's
        // failure rate. While OPEN, the call short-circuits before Retry/RestOperations
        // ever run — no wasted attempts against a known-down dependency.
        Supplier<Optional<AvailabilityApiResponse>> decorated = CircuitBreaker.decorateSupplier(
                circuitBreaker, Retry.decorateSupplier(retry, () -> doFetch(url)));

        try {
            Optional<AvailabilityApiResponse> result = decorated.get();
            success = result.isPresent();
            return result;
        } catch (CallNotPermittedException e) {
            log.warn("Availability API circuit breaker is OPEN; skipping call, preserving last known availability data");
            return Optional.empty();
        } catch (Exception e) {
            log.error("Availability API call failed after retries exhausted: {}", e.getMessage());
            return Optional.empty();
        } finally {
            sample.stop(Timer.builder(LATENCY_METRIC_NAME)
                    .tag("outcome", success ? "success" : "failure")
                    .register(meterRegistry));
        }
    }

    /**
     * A single fetch attempt. Exceptions thrown here that are listed in the
     * {@code availabilityApi} retry instance's {@code retry-exceptions} config
     * (connection/timeout errors, 5xx, HTTP 429) propagate so the {@link Retry}
     * decorator can retry them; everything else is handled locally.
     */
    private Optional<AvailabilityApiResponse> doFetch(String url) {
        log.debug("Fetching availability from {}", url);

        AvailabilityApiResponse response;
        try {
            response = restTemplate.getForObject(url, AvailabilityApiResponse.class);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                log.warn("Availability API rate-limited (429), will retry per policy");
                throw e; // retryable — rethrow for resilience4j Retry to catch
            }
            // Non-retryable 4xx (likely a configuration/auth error): give up immediately,
            // and don't let it count against the circuit breaker's failure rate.
            log.error("Availability API returned client error {}: {}", e.getStatusCode(), e.getMessage());
            return Optional.empty();
        } catch (HttpServerErrorException | ResourceAccessException e) {
            log.warn("Availability API transient error, will retry per policy: {}", e.getMessage());
            throw e; // retryable
        }

        if (response == null || response.items() == null || response.items().isEmpty()) {
            log.warn("Availability API returned empty/null response");
            // Do not retry empty responses — treat as transient data absence, not a fault
            return Optional.empty();
        }

        log.info("Availability API returned {} items", response.items().size());
        return Optional.of(response);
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
}
