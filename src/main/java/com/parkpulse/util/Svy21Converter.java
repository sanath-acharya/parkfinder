package com.parkpulse.util;

import org.springframework.stereotype.Component;

/**
 * Converts SVY21 (Singapore's local coordinate system) to WGS84 lat/lng.
 *
 * The Singapore dataset uses SVY21 projected coordinates (x_coord, y_coord) in meters,
 * with origin at approximately 1°22'02.9154"N, 103°49'31.9752"E.
 *
 * Algorithm reference: Survey Department of Singapore technical notes on SVY21.
 * This implementation uses the standard Helmert 7-parameter transformation approach
 * via the Cassini-Soldner / Modified Transverse Mercator projection.
 *
 * The approach below is the well-known closed-form iterative inversion of the
 * SVY21 forward projection used by Singapore's Survey Department.
 */
@Component
public class Svy21Converter {

    // WGS84 ellipsoid parameters
    private static final double A = 6378137.0;          // semi-major axis (m)
    private static final double F = 1.0 / 298.257223563; // flattening
    private static final double B = A * (1 - F);         // semi-minor axis

    // SVY21 projection constants
    private static final double LAT_0 = Math.toRadians(1.366666666666667);  // origin latitude  1°22'N
    private static final double LON_0 = Math.toRadians(103.833333333333333); // origin longitude 103°50'E
    private static final double N_0   = 38744.572;  // false northing (m)
    private static final double E_0   = 28001.642;  // false easting  (m)
    private static final double K_0   = 1.0;        // scale factor

    private static final double E2 = 2 * F - F * F;
    private static final double E4 = E2 * E2;
    private static final double E6 = E4 * E2;

    // Pre-computed series coefficients for Meridional arc
    private static final double A0 = 1 - E2 / 4 - 3 * E4 / 64 - 5 * E6 / 256;
    private static final double A2 = 3.0 / 8 * (E2 + E4 / 4 + 15 * E6 / 128);
    private static final double A4 = 15.0 / 256 * (E4 + 3 * E6 / 4);
    private static final double A6 = 35 * E6 / 3072;

    public record LatLng(double latitude, double longitude) {}

    /**
     * Converts SVY21 (easting, northing) to WGS84 (latitude, longitude in degrees).
     *
     * @param easting  x_coord from the dataset (meters east of false origin)
     * @param northing y_coord from the dataset (meters north of false origin)
     * @return WGS84 latitude and longitude in decimal degrees
     * @throws IllegalArgumentException if coordinates are outside reasonable SVY21 bounds
     */
    public LatLng toWgs84(double easting, double northing) {
        validateSvy21Input(easting, northing);

        double N = northing - N_0;
        double E = easting - E_0;

        double M0 = meridionalArc(LAT_0);
        double M  = M0 + N / K_0;

        double mu = M / (A * A0);

        // Footprint latitude via series expansion
        double e1 = (1 - Math.sqrt(1 - E2)) / (1 + Math.sqrt(1 - E2));
        double lat1 = mu
                + (3 * e1 / 2 - 27 * e1 * e1 * e1 / 32) * Math.sin(2 * mu)
                + (21 * e1 * e1 / 16 - 55 * e1 * e1 * e1 * e1 / 32) * Math.sin(4 * mu)
                + (151 * e1 * e1 * e1 / 96) * Math.sin(6 * mu)
                + (1097 * e1 * e1 * e1 * e1 / 512) * Math.sin(8 * mu);

        double sinLat1 = Math.sin(lat1);
        double tanLat1 = Math.tan(lat1);
        double cosLat1 = Math.cos(lat1);

        double rho1 = A * (1 - E2) / Math.pow(1 - E2 * sinLat1 * sinLat1, 1.5);
        double nu1  = A / Math.sqrt(1 - E2 * sinLat1 * sinLat1);

        double T1 = tanLat1 * tanLat1;
        double C1 = E2 * cosLat1 * cosLat1 / (1 - E2);
        double D  = E / (nu1 * K_0);

        double latRad = lat1 - (nu1 * tanLat1 / rho1)
                * (D * D / 2
                - (5 + 3 * T1 + 10 * C1 - 4 * C1 * C1 - 9 * E2) * D * D * D * D / 24
                + (61 + 90 * T1 + 298 * C1 + 45 * T1 * T1 - 252 * E2 - 3 * C1 * C1) * D * D * D * D * D * D / 720);

        double lonRad = LON_0 + (D
                - (1 + 2 * T1 + C1) * D * D * D / 6
                + (5 - 2 * C1 + 28 * T1 - 3 * C1 * C1 + 8 * E2 + 24 * T1 * T1) * D * D * D * D * D / 120)
                / cosLat1;

        return new LatLng(Math.toDegrees(latRad), Math.toDegrees(lonRad));
    }

    private double meridionalArc(double lat) {
        return A * (A0 * lat
                - A2 * Math.sin(2 * lat)
                + A4 * Math.sin(4 * lat)
                - A6 * Math.sin(6 * lat));
    }

    /**
     * SVY21 covers Singapore's territory roughly:
     *   Easting:  ~9000 – 48000 m
     *   Northing: ~15000 – 56000 m
     * Reject wildly out-of-range values.
     */
    private void validateSvy21Input(double easting, double northing) {
        if (easting < 0 || easting > 100_000 || northing < 0 || northing > 100_000) {
            throw new IllegalArgumentException(
                    "SVY21 coordinates out of expected range: easting=%f, northing=%f"
                            .formatted(easting, northing));
        }
    }
}
