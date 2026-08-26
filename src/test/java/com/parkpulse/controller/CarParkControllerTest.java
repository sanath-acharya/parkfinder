package com.parkpulse.controller;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.dto.NearbyCarParkDto;
import com.parkpulse.service.NearbySearchService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(CarParkController.class)
class CarParkControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NearbySearchService nearbySearchService;

    @MockBean
    private ParkPulseProperties parkPulseProperties;

    @Test
    void validRequest_returnsResults() throws Exception {
        setupProperties();
        var dto = new NearbyCarParkDto("HE12", "BLK 5 JALAN BESAR", 1.3522, 103.8200,
                125.3, 31, 105, "C", Instant.now(), false);
        when(nearbySearchService.findNearby(anyDouble(), anyDouble(), anyDouble(), anyInt()))
                .thenReturn(List.of(dto));

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "103.8198"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results").isArray())
                .andExpect(jsonPath("$.results[0].carParkId").value("HE12"))
                .andExpect(jsonPath("$.results[0].availableLots").value(31))
                .andExpect(jsonPath("$.results[0].stale").value(false));
    }

    @Test
    void invalidLatitude_returns400() throws Exception {
        setupProperties();

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "91")
                        .param("longitude", "103.8198"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void invalidLongitude_returns400() throws Exception {
        setupProperties();

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "181"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void negativeRadius_returns400() throws Exception {
        setupProperties();

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "103.8198")
                        .param("radius", "-500"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void excessiveRadius_returns400() throws Exception {
        setupProperties();

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "103.8198")
                        .param("radius", "999999"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void zeroLimit_returns400() throws Exception {
        setupProperties();

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "103.8198")
                        .param("limit", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void excessiveLimit_returns400() throws Exception {
        setupProperties();

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "103.8198")
                        .param("limit", "9999"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
    }

    @Test
    void missingLatitude_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("longitude", "103.8198"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void emptyResults_returns200WithEmptyArray() throws Exception {
        setupProperties();
        when(nearbySearchService.findNearby(anyDouble(), anyDouble(), anyDouble(), anyInt()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/v1/carparks/nearby")
                        .param("latitude", "1.3521")
                        .param("longitude", "103.8198"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results").isArray())
                .andExpect(jsonPath("$.results").isEmpty());
    }

    private void setupProperties() {
        var search = new ParkPulseProperties.SearchProperties(10000, 50, 2000, 10);
        var freshness = new ParkPulseProperties.FreshnessProperties(10);
        var avail = new ParkPulseProperties.AvailabilityProperties("", 5, 15, 3, 100L);
        var dataset = new ParkPulseProperties.DatasetProperties("", "", 500);
        var sync = new ParkPulseProperties.SyncProperties("0 */5 * * * *");
        when(parkPulseProperties.search()).thenReturn(search);
        when(parkPulseProperties.freshness()).thenReturn(freshness);
    }
}
