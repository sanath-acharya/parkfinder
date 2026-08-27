package com.parkpulse.service;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.dto.NearbyCarParkDto;
import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import com.parkpulse.repository.CarParkRepository;
import com.parkpulse.util.HaversineDistanceCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NearbySearchServiceTest {

    @Mock
    private CarParkRepository carParkRepository;

    @Mock
    private NearbySearchCacheService cacheService;

    private NearbySearchService service;

    private static final double USER_LAT = 1.3521;
    private static final double USER_LON = 103.8198;

    @BeforeEach
    void setUp() {
        var calc = new HaversineDistanceCalculator();
        var search = new ParkPulseProperties.SearchProperties(10000, 50, 2000, 10);
        var freshness = new ParkPulseProperties.FreshnessProperties(10);
        var avail = new ParkPulseProperties.AvailabilityProperties("", 5, 15);
        var dataset = new ParkPulseProperties.DatasetProperties("", "", 500);
        var sync = new ParkPulseProperties.SyncProperties("0 */5 * * * *");
        var cache = new ParkPulseProperties.CacheProperties(false, 30, 200);
        var rateLimit = new ParkPulseProperties.RateLimitProperties(false, 60, 60, 60);
        var props = new ParkPulseProperties(dataset, avail, freshness, sync, search, cache, rateLimit);
        // Cache is always a miss in these tests so every scenario exercises the
        // database path; cache-specific behaviour is covered by NearbySearchCacheServiceTest.
        when(cacheService.buildKey(anyDouble(), anyDouble(), anyDouble(), anyInt())).thenReturn("test-key");
        when(cacheService.get(anyString())).thenReturn(Optional.empty());
        when(cacheService.lockFor(anyString())).thenReturn(new Object());
        service = new NearbySearchService(carParkRepository, calc, props, cacheService);
    }

    @Test
    void nearbyCarPark_withAvailability_isReturned() {
        CarPark cp = makeCarPark("HE12", 1.3522, 103.8200, makeAvailability(31, 105, false));
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(cp));

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 2000, 10);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().carParkId()).isEqualTo("HE12");
        assertThat(results.getFirst().availableLots()).isEqualTo(31);
        assertThat(results.getFirst().stale()).isFalse();
    }

    @Test
    void farAwayCarPark_beyondRadius_isExcluded() {
        // Place car park 5km away, search within 1km
        CarPark cp = makeCarPark("FAR1", 1.3970, 103.8198, makeAvailability(10, 50, false));
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(cp));

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 1000, 10);

        assertThat(results).isEmpty();
    }

    @Test
    void carParkWithZeroAvailability_isExcluded() {
        CarPark cp = makeCarPark("FULL", 1.3522, 103.8200, makeAvailability(0, 100, false));
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(cp));

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 2000, 10);

        assertThat(results).isEmpty();
    }

    @Test
    void carParkWithStaleAvailability_markedStaleInResponse() {
        CarPark cp = makeCarPark("STALE", 1.3522, 103.8200, makeAvailability(5, 100, true));
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(cp));

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 2000, 10);

        // Stale but has lots — still included, just marked stale
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().stale()).isTrue();
    }

    @Test
    void results_sortedByDistanceAscending() {
        CarPark close = makeCarPark("CLOSE", 1.3523, 103.8200, makeAvailability(5, 50, false));
        CarPark medium = makeCarPark("MED",   1.3540, 103.8210, makeAvailability(5, 50, false));
        CarPark far    = makeCarPark("FAR",   1.3600, 103.8250, makeAvailability(5, 50, false));
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(far, close, medium)); // deliberately unsorted

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 10000, 10);

        assertThat(results).hasSize(3);
        assertThat(results.get(0).distanceMeters())
                .isLessThanOrEqualTo(results.get(1).distanceMeters());
        assertThat(results.get(1).distanceMeters())
                .isLessThanOrEqualTo(results.get(2).distanceMeters());
    }

    @Test
    void limitIsApplied() {
        var cps = List.of(
                makeCarPark("CP1", 1.3522, 103.8200, makeAvailability(5, 50, false)),
                makeCarPark("CP2", 1.3524, 103.8202, makeAvailability(5, 50, false)),
                makeCarPark("CP3", 1.3526, 103.8204, makeAvailability(5, 50, false))
        );
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(cps);

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 2000, 2);

        assertThat(results).hasSize(2);
    }

    @Test
    void noAvailability_isExcluded() {
        CarPark cp = makeCarPark("NOAVAIL", 1.3522, 103.8200, null);
        when(carParkRepository.findWithinBoundingBox(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(List.of(cp));

        List<NearbyCarParkDto> results = service.findNearby(USER_LAT, USER_LON, 2000, 10);

        assertThat(results).isEmpty();
    }

    private CarPark makeCarPark(String no, double lat, double lon, CarParkAvailability avail) {
        CarPark cp = new CarPark();
        cp.setCarParkNo(no);
        cp.setLatitude(lat);
        cp.setLongitude(lon);
        cp.setAddress("Test address " + no);
        if (avail != null) {
            avail.setCarPark(cp);
            cp.setAvailability(avail);
        }
        return cp;
    }

    private CarParkAvailability makeAvailability(int available, int total, boolean stale) {
        CarParkAvailability a = new CarParkAvailability();
        a.setLotsAvailable(available);
        a.setTotalLots(total);
        a.setLotType("C");
        a.setObservedAt(Instant.now());
        a.setLastSuccessfulSyncAt(stale ? Instant.now().minusSeconds(3600) : Instant.now());
        a.setStale(stale);
        return a;
    }
}
