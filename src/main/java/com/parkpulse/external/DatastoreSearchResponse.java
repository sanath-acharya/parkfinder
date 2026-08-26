package com.parkpulse.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Root response from data.gov.sg datastore_search API */
public record DatastoreSearchResponse(
        boolean success,
        DatastoreResult result
) {
    public record DatastoreResult(
            @JsonProperty("resource_id") String resourceId,
            List<CarParkRecord> records,
            int total,
            int limit
    ) {}

    public record CarParkRecord(
            @JsonProperty("car_park_no") String carParkNo,
            @JsonProperty("address") String address,
            @JsonProperty("x_coord") String xCoord,
            @JsonProperty("y_coord") String yCoord,
            @JsonProperty("car_park_type") String carParkType,
            @JsonProperty("type_of_parking_system") String typeOfParkingSystem,
            @JsonProperty("short_term_parking") String shortTermParking,
            @JsonProperty("free_parking") String freeParking,
            @JsonProperty("night_parking") String nightParking
    ) {}
}
