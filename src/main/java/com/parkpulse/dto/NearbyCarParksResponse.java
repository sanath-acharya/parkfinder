package com.parkpulse.dto;

import java.util.List;

public record NearbyCarParksResponse(
        List<NearbyCarParkDto> results
) {
    public static NearbyCarParksResponse of(List<NearbyCarParkDto> results) {
        return new NearbyCarParksResponse(results);
    }
}
