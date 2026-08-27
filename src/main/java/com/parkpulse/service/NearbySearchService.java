package com.parkpulse.service;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.dto.NearbyCarParkDto;
import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import com.parkpulse.repository.CarParkRepository;
import com.parkpulse.util.HaversineDistanceCalculator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * Searches for car parks near a given coordinate with available lots.
 *
 * Strategy:
 * 1. Check the Redis cache-aside layer (see {@link NearbySearchCacheService}); return on hit.
 * 2. On miss, compute a bounding box (fast DB pre-filter).
 * 3. Load candidate car parks with availability in one query (avoids N+1).
 * 4. Apply accurate Haversine distance, filtering by radius.
 * 5. Exclude car parks with zero or no availability, or stale data per policy.
 * 6. Sort ascending by distance, apply limit, populate the cache.
 */
@Service
public class NearbySearchService {

    private static final Logger log = LoggerFactory.getLogger(NearbySearchService.class);

    private final CarParkRepository carParkRepository;
    private final HaversineDistanceCalculator distanceCalculator;
    private final ParkPulseProperties properties;
    private final NearbySearchCacheService cacheService;

    public NearbySearchService(
            CarParkRepository carParkRepository,
            HaversineDistanceCalculator distanceCalculator,
            ParkPulseProperties properties,
            NearbySearchCacheService cacheService) {
        this.carParkRepository = carParkRepository;
        this.distanceCalculator = distanceCalculator;
        this.properties = properties;
        this.cacheService = cacheService;
    }

    @Transactional(readOnly = true)
    public List<NearbyCarParkDto> findNearby(
            double latitude, double longitude, double radiusMeters, int limit) {

        log.debug("Searching for car parks near ({},{}) within {}m, limit {}",
                latitude, longitude, radiusMeters, limit);

        String cacheKey = cacheService.buildKey(latitude, longitude, radiusMeters, limit);
        var cached = cacheService.get(cacheKey);
        if (cached.isPresent()) {
            return cached.get();
        }

        // Coalesce concurrent misses for the identical key within this instance so a
        // burst of requests for the same location does not all hit PostgreSQL at once.
        synchronized (cacheService.lockFor(cacheKey)) {
            var cachedAfterLock = cacheService.get(cacheKey);
            if (cachedAfterLock.isPresent()) {
                return cachedAfterLock.get();
            }

            List<NearbyCarParkDto> result = searchDatabase(latitude, longitude, radiusMeters, limit);
            cacheService.put(cacheKey, result);
            return result;
        }
    }

    private List<NearbyCarParkDto> searchDatabase(
            double latitude, double longitude, double radiusMeters, int limit) {

        var bbox = distanceCalculator.boundingBox(latitude, longitude, radiusMeters);

        List<CarPark> candidates = carParkRepository.findWithinBoundingBox(
                bbox.minLat(), bbox.maxLat(), bbox.minLon(), bbox.maxLon());

        log.debug("Bounding box returned {} candidates", candidates.size());

        Instant staleThreshold = Instant.now()
                .minus(properties.freshness().staleAfterDuration());

        return candidates.stream()
                .map(cp -> toDto(cp, latitude, longitude, staleThreshold))
                .filter(dto -> dto != null)
                .filter(dto -> dto.distanceMeters() <= radiusMeters)
                .filter(dto -> dto.availableLots() > 0)
                .sorted(Comparator.comparingDouble(NearbyCarParkDto::distanceMeters))
                .limit(limit)
                .toList();
    }

    private NearbyCarParkDto toDto(CarPark cp, double userLat, double userLon, Instant staleThreshold) {
        CarParkAvailability avail = cp.getAvailability();

        if (avail == null) {
            // No availability data at all — cannot include in results
            return null;
        }

        boolean isStale = avail.isStale()
                || avail.getLastSuccessfulSyncAt().isBefore(staleThreshold);

        double distance = distanceCalculator.distanceMeters(
                userLat, userLon, cp.getLatitude(), cp.getLongitude());

        return new NearbyCarParkDto(
                cp.getCarParkNo(),
                cp.getAddress(),
                cp.getLatitude(),
                cp.getLongitude(),
                distance,
                avail.getLotsAvailable(),
                avail.getTotalLots(),
                avail.getLotType(),
                avail.getObservedAt(),
                isStale
        );
    }
}

