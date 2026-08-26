package com.parkpulse.util;

import org.springframework.stereotype.Component;

/**
 * Haversine distance calculation between two WGS84 coordinate pairs.
 *
 * The Haversine formula calculates great-circle distance on a sphere.
 * Earth radius used: 6,371,000 metres (IUGG mean radius).
 *
 * Trade-off: Haversine assumes a perfect sphere, introducing ~0.5% error
 * compared to Vincenty (ellipsoidal). For Singapore's relatively small area
 * this is well within acceptable bounds for a proximity search.
 */
@Component
public class HaversineDistanceCalculator {

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    /**
     * Returns the great-circle distance in metres between two WGS84 points.
     */
    public double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);

        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);

        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_METERS * c;
    }

    /**
     * Calculates a bounding box for a given center and radius.
     * This is an approximation: 1 degree latitude ≈ 111,320 m.
     * The longitude delta is adjusted by cos(latitude).
     * Used as a fast DB pre-filter; Haversine confirms actual distances.
     */
    public BoundingBox boundingBox(double centerLat, double centerLon, double radiusMeters) {
        double latDelta = radiusMeters / 111_320.0;
        double lonDelta = radiusMeters / (111_320.0 * Math.cos(Math.toRadians(centerLat)));

        return new BoundingBox(
                centerLat - latDelta,
                centerLat + latDelta,
                centerLon - lonDelta,
                centerLon + lonDelta
        );
    }

    public record BoundingBox(double minLat, double maxLat, double minLon, double maxLon) {}
}
