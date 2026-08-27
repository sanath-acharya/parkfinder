package com.parkpulse.client;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.external.AvailabilityApiResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestOperations;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AvailabilityClientTest {

    @Mock
    private RestOperations restTemplate;

    private AvailabilityClient client;

    @BeforeEach
    void setUp() {
        client = buildClient(2, /* minimumNumberOfCalls */ 100);
    }

    /**
     * Builds a client backed by real (not mocked) resilience4j registries, so tests
     * exercise the actual Retry + CircuitBreaker composition used in production.
     * {@code minimumNumberOfCalls} is set high by default so ordinary retry tests never
     * trip the breaker; the circuit-breaker test below lowers it deliberately.
     */
    private AvailabilityClient buildClient(int maxAttempts, int minimumNumberOfCalls) {
        var avail = new ParkPulseProperties.AvailabilityProperties(
                "https://api.data.gov.sg/v1/transport/carpark-availability", 5, 15);
        var dataset = new ParkPulseProperties.DatasetProperties("", "", 500);
        var freshness = new ParkPulseProperties.FreshnessProperties(10);
        var sync = new ParkPulseProperties.SyncProperties("0 */5 * * * *");
        var search = new ParkPulseProperties.SearchProperties(10000, 50, 2000, 10);
        var cache = new ParkPulseProperties.CacheProperties(false, 30, 200);
        var rateLimit = new ParkPulseProperties.RateLimitProperties(false, 60, 60, 60);
        var props = new ParkPulseProperties(dataset, avail, freshness, sync, search, cache, rateLimit);

        var retryConfig = RetryConfig.custom()
                .maxAttempts(maxAttempts)
                .waitDuration(Duration.ofMillis(0))
                .retryExceptions(ResourceAccessException.class, HttpServerErrorException.class,
                        HttpClientErrorException.TooManyRequests.class)
                .build();
        var circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(minimumNumberOfCalls)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .build();

        return new AvailabilityClient(restTemplate, props,
                RetryRegistry.of(retryConfig), CircuitBreakerRegistry.of(circuitBreakerConfig),
                new SimpleMeterRegistry());
    }


    @Test
    void successfulResponse_returnsData() {
        var item = new AvailabilityApiResponse.AvailabilityItem("2026-08-26T12:00:00+08:00",
                List.of(new AvailabilityApiResponse.CarparkData("HE12", "2026-08-26T12:00:00",
                        List.of(new AvailabilityApiResponse.CarparkInfo("C", "31", "105")))));
        var response = new AvailabilityApiResponse(List.of(item));

        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenReturn(response);

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isPresent();
        assertThat(result.get().items()).hasSize(1);
    }

    @Test
    void nullResponse_returnsEmpty() {
        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenReturn(null);

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isEmpty();
    }

    @Test
    void http5xx_retriesAndReturnsEmpty() {
        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isEmpty();
        // 2 retries configured
        verify(restTemplate, times(2)).getForObject(anyString(), eq(AvailabilityApiResponse.class));
    }

    @Test
    void http429_retriesAndReturnsEmpty() {
        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenThrow(HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests",
                        org.springframework.http.HttpHeaders.EMPTY, new byte[0], null));

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isEmpty();
        verify(restTemplate, times(2)).getForObject(anyString(), eq(AvailabilityApiResponse.class));
    }

    @Test
    void http4xx_noRetry_returnsEmpty() {
        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenThrow(new HttpClientErrorException(HttpStatus.BAD_REQUEST));

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isEmpty();
        // No retry for 4xx (except 429)
        verify(restTemplate, times(1)).getForObject(anyString(), eq(AvailabilityApiResponse.class));
    }

    @Test
    void timeout_retriesAndReturnsEmpty() {
        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenThrow(new ResourceAccessException("Connection timed out"));

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isEmpty();
        verify(restTemplate, times(2)).getForObject(anyString(), eq(AvailabilityApiResponse.class));
    }

    @Test
    void firstAttemptFails_secondSucceeds_returnsData() {
        var item = new AvailabilityApiResponse.AvailabilityItem("2026-08-26T12:00:00+08:00",
                List.of(new AvailabilityApiResponse.CarparkData("HE12", "2026-08-26T12:00:00",
                        List.of(new AvailabilityApiResponse.CarparkInfo("C", "31", "105")))));
        var response = new AvailabilityApiResponse(List.of(item));

        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenThrow(new ResourceAccessException("timeout"))
                .thenReturn(response);

        Optional<AvailabilityApiResponse> result = client.fetchAvailability();

        assertThat(result).isPresent();
    }

    @Test
    void extractCarparkData_returnsCorrectList() {
        var info = new AvailabilityApiResponse.CarparkInfo("C", "31", "105");
        var cpData = new AvailabilityApiResponse.CarparkData("HE12", "2026-08-26T12:00:00", List.of(info));
        var item = new AvailabilityApiResponse.AvailabilityItem("ts", List.of(cpData));
        var response = new AvailabilityApiResponse(List.of(item));

        var result = client.extractCarparkData(response);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().carparkNumber()).isEqualTo("HE12");
    }

    @Test
    void circuitBreakerOpens_afterRepeatedFailures_shortCircuitsWithoutCallingRestTemplate() {
        // 1 attempt per call (no retry noise), breaker trips after 4 calls all failing.
        var breakerClient = buildClient(1, 4);
        when(restTemplate.getForObject(anyString(), eq(AvailabilityApiResponse.class)))
                .thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        for (int i = 0; i < 4; i++) {
            assertThat(breakerClient.fetchAvailability()).isEmpty();
        }
        verify(restTemplate, times(4)).getForObject(anyString(), eq(AvailabilityApiResponse.class));

        // Breaker should now be OPEN: a further call must short-circuit without ever
        // reaching RestOperations (invocation count stays at 4).
        assertThat(breakerClient.fetchAvailability()).isEmpty();
        verify(restTemplate, times(4)).getForObject(anyString(), eq(AvailabilityApiResponse.class));
    }
}
