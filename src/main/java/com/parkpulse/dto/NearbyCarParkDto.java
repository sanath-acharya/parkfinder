package com.parkpulse.dto;

import java.time.Instant;

public record NearbyCarParkDto(
        String carParkId,
        String address,
        double latitude,
        double longitude,
        double distanceMeters,
        int availableLots,
        int totalLots,
        String lotType,
        Instant availabilityObservedAt,
        boolean stale
) {}
