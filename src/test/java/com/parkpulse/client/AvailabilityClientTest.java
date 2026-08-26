package com.parkpulse.client;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.external.AvailabilityApiResponse;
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
        // Build properties with 2 retries and 0ms delay for fast tests
        var avail = new ParkPulseProperties.AvailabilityProperties(
                "https://api.data.gov.sg/v1/transport/carpark-availability",
                5, 15, 2, 0L);
        var dataset = new ParkPulseProperties.DatasetProperties("", "", 500);
        var freshness = new ParkPulseProperties.FreshnessProperties(10);
        var sync = new ParkPulseProperties.SyncProperties("0 */5 * * * *");
        var search = new ParkPulseProperties.SearchProperties(10000, 50, 2000, 10);
        var props = new ParkPulseProperties(dataset, avail, freshness, sync, search);
        client = new AvailabilityClient(restTemplate, props);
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
                .thenThrow(new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS));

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
}
