package com.parkpulse.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Root response from https://api.data.gov.sg/v1/transport/carpark-availability */
public record AvailabilityApiResponse(
        List<AvailabilityItem> items
) {
    public record AvailabilityItem(
            String timestamp,
            @JsonProperty("carpark_data") List<CarparkData> carparkData
    ) {}

    public record CarparkData(
            @JsonProperty("carpark_number") String carparkNumber,
            @JsonProperty("update_datetime") String updateDatetime,
            @JsonProperty("carpark_info") List<CarparkInfo> carparkInfo
    ) {}

    public record CarparkInfo(
            @JsonProperty("lot_type") String lotType,
            @JsonProperty("lots_available") String lotsAvailable,
            @JsonProperty("total_lots") String totalLots
    ) {}
}
