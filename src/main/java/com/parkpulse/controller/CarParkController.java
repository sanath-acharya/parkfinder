package com.parkpulse.controller;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.dto.CarParkDetailDto;
import com.parkpulse.dto.NearbyCarParksResponse;
import com.parkpulse.service.CarParkDetailService;
import com.parkpulse.service.NearbySearchService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for nearby car park search.
 */
@RestController
@RequestMapping("/api/v1/carparks")
public class CarParkController {

    private final NearbySearchService nearbySearchService;
    private final CarParkDetailService carParkDetailService;
    private final ParkPulseProperties properties;

    public CarParkController(NearbySearchService nearbySearchService,
                              CarParkDetailService carParkDetailService,
                              ParkPulseProperties properties) {
        this.nearbySearchService = nearbySearchService;
        this.carParkDetailService = carParkDetailService;
        this.properties = properties;
    }

    /**
     * Find available car parks near the given coordinates.
     *
     * @param latitude   WGS84 latitude (-90 to 90)
     * @param longitude  WGS84 longitude (-180 to 180)
     * @param radius     Search radius in metres (default 2000, max 10000)
     * @param limit      Max results to return (default 10, max 50)
     */
    @GetMapping("/nearby")
    public ResponseEntity<NearbyCarParksResponse> nearby(
            @RequestParam double latitude,
            @RequestParam double longitude,
            @RequestParam(required = false) Double radius,
            @RequestParam(required = false) Integer limit
    ) {
        validateCoordinates(latitude, longitude);

        var search = properties.search();
        double effectiveRadius = radius != null ? radius : search.defaultRadiusMeters();
        int effectiveLimit = limit != null ? limit : search.defaultLimit();

        validateRadius(effectiveRadius, search.maxRadiusMeters());
        validateLimit(effectiveLimit, search.maxResults());

        var results = nearbySearchService.findNearby(latitude, longitude, effectiveRadius, effectiveLimit);
        return ResponseEntity.ok(NearbyCarParksResponse.of(results));
    }

    /**
     * Fetch a single car park's details and latest known availability by its
     * {@code carParkNo} identifier (e.g. {@code HE12}).
     */
    @GetMapping("/{carParkId}")
    public ResponseEntity<CarParkDetailDto> getCarPark(@PathVariable String carParkId) {
        return ResponseEntity.ok(carParkDetailService.findByCarParkId(carParkId));
    }

    private void validateCoordinates(double latitude, double longitude) {
        if (latitude < -90 || latitude > 90) {
            throw new IllegalArgumentException("latitude must be between -90 and 90");
        }
        if (longitude < -180 || longitude > 180) {
            throw new IllegalArgumentException("longitude must be between -180 and 180");
        }
    }

    private void validateRadius(double radius, int maxRadius) {
        if (radius <= 0) {
            throw new IllegalArgumentException("radius must be positive");
        }
        if (radius > maxRadius) {
            throw new IllegalArgumentException(
                    "radius must not exceed %d metres".formatted(maxRadius));
        }
    }

    private void validateLimit(int limit, int maxLimit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        if (limit > maxLimit) {
            throw new IllegalArgumentException(
                    "limit must not exceed %d".formatted(maxLimit));
        }
    }
}
