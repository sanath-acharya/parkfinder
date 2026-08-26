package com.parkpulse.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HaversineDistanceCalculatorTest {

    private final HaversineDistanceCalculator calc = new HaversineDistanceCalculator();

    @Test
    void samePoint_returnsZero() {
        double d = calc.distanceMeters(1.3521, 103.8198, 1.3521, 103.8198);
        assertThat(d).isLessThan(0.001);
    }

    @Test
    void knownDistance_OrchardToMarinaCenter() {
        // Orchard MRT: 1.3040, 103.8318
        // Marina Bay Sands: 1.2834, 103.8607
        // Expected ~4000m (approximately)
        double d = calc.distanceMeters(1.3040, 103.8318, 1.2834, 103.8607);
        assertThat(d).isBetween(3500.0, 4500.0);
    }

    @Test
    void resultsAreSortable() {
        double dClose  = calc.distanceMeters(1.3521, 103.8198, 1.3530, 103.8200);
        double dFar    = calc.distanceMeters(1.3521, 103.8198, 1.4000, 103.8700);
        assertThat(dClose).isLessThan(dFar);
    }

    @Test
    void radiusFiltering_closerWithin_furtherOutside() {
        double radiusMeters = 500.0;
        double close  = calc.distanceMeters(1.3521, 103.8198, 1.3525, 103.8200);
        double far    = calc.distanceMeters(1.3521, 103.8198, 1.3700, 103.8500);

        assertThat(close).isLessThanOrEqualTo(radiusMeters);
        assertThat(far).isGreaterThan(radiusMeters);
    }

    @Test
    void boundingBox_containsCenterPoint() {
        var bbox = calc.boundingBox(1.3521, 103.8198, 1000.0);
        assertThat(bbox.minLat()).isLessThan(1.3521);
        assertThat(bbox.maxLat()).isGreaterThan(1.3521);
        assertThat(bbox.minLon()).isLessThan(103.8198);
        assertThat(bbox.maxLon()).isGreaterThan(103.8198);
    }

    @Test
    void boundingBox_roughlyCoverRadius() {
        // A point 800m away should fall within a 1000m bounding box
        double lat = 1.3521;
        double lon = 103.8198;
        var bbox = calc.boundingBox(lat, lon, 1000.0);

        // 800m north in latitude degrees
        double latDelta = 800.0 / 111_320.0;
        double nearbyLat = lat + latDelta;

        assertThat(nearbyLat).isBetween(bbox.minLat(), bbox.maxLat());
    }
}
