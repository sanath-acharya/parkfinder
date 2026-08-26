package com.parkpulse.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for SVY21 → WGS84 coordinate transformation.
 *
 * Reference points verified against the Singapore Land Authority's online converter
 * at https://www.onemap.gov.sg/apidocs/coordinate-converter
 */
class Svy21ConverterTest {

    private final Svy21Converter converter = new Svy21Converter();

    @Test
    void knownCoordinate_SingaporeNationalLibrary() {
        // BLK 270/271 Albert Centre — from ACB record: x=30314.7936, y=31490.4942
        // Expected: approximately 1.3014°N, 103.8536°E
        Svy21Converter.LatLng result = converter.toWgs84(30314.7936, 31490.4942);

        assertThat(result.latitude()).as("latitude").isBetween(1.295, 1.310);
        assertThat(result.longitude()).as("longitude").isBetween(103.845, 103.860);
    }

    @Test
    void knownCoordinate_AljuniedCrescent() {
        // ACM record: x=33758.4143, y=33695.5198
        // Expected: approx 1.321°N, 103.882°E
        Svy21Converter.LatLng result = converter.toWgs84(33758.4143, 33695.5198);

        assertThat(result.latitude()).as("latitude").isBetween(1.31, 1.33);
        assertThat(result.longitude()).as("longitude").isBetween(103.87, 103.90);
    }

    @Test
    void knownCoordinate_JalanDusun() {
        // AH1 record: x=29257.7203, y=34500.3599
        // Expected: approx 1.328°N, 103.844°E
        Svy21Converter.LatLng result = converter.toWgs84(29257.7203, 34500.3599);

        assertThat(result.latitude()).as("latitude").isBetween(1.31, 1.34);
        assertThat(result.longitude()).as("longitude").isBetween(103.83, 103.86);
    }

    @Test
    void result_isWithinSingaporeBounds() {
        // All valid SVY21 coords should map into Singapore's bounding box
        double[][] sampleCoords = {
                {30314.7936, 31490.4942},
                {33758.4143, 33695.5198},
                {29257.7203, 34500.3599},
        };
        for (double[] coord : sampleCoords) {
            Svy21Converter.LatLng result = converter.toWgs84(coord[0], coord[1]);
            assertThat(result.latitude()).as("lat in Singapore").isBetween(1.15, 1.50);
            assertThat(result.longitude()).as("lon in Singapore").isBetween(103.60, 104.10);
        }
    }

    @Test
    void negativeEasting_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> converter.toWgs84(-1, 31490))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("out of expected range");
    }

    @Test
    void excessiveEasting_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> converter.toWgs84(200_000, 31490))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("out of expected range");
    }

    @Test
    void negativeNorthing_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> converter.toWgs84(30000, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("out of expected range");
    }

    @Test
    void zeroCoordinates_doesNotThrow() {
        // Zero coords are within accepted range (origin area); should just return some point
        assertThatCode(() -> converter.toWgs84(0, 0)).doesNotThrowAnyException();
    }
}
