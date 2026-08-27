package com.parkpulse.dto;

import java.time.Instant;

/**
 * A single car park's details, including its latest known availability if any has
 * ever been synced. Unlike {@link NearbyCarParkDto}, a car park with no availability
 * data yet (or currently stale) is still returned — the availability fields are simply
 * {@code null}/absent rather than the record being excluded, since this is a direct
 * lookup by ID rather than a "show me what's usable nearby" search.
 */
public record CarParkDetailDto(
        String carParkId,
        String address,
        double latitude,
        double longitude,
        Integer availableLots,
        Integer totalLots,
        String lotType,
        Instant availabilityObservedAt,
        Boolean stale
) {}
