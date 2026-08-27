package com.parkpulse.service;

import com.parkpulse.client.AvailabilityClient;
import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import com.parkpulse.external.AvailabilityApiResponse;
import com.parkpulse.repository.CarParkAvailabilityRepository;
import com.parkpulse.repository.CarParkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AvailabilitySyncServiceTest {

    @Mock private AvailabilityClient availabilityClient;
    @Mock private CarParkRepository carParkRepository;
    @Mock private CarParkAvailabilityRepository availabilityRepository;
    @Mock private PlatformTransactionManager transactionManager;

    private AvailabilitySyncService syncService;

    @BeforeEach
    void setUp() {
        var avail = new ParkPulseProperties.AvailabilityProperties("url", 5, 15);
        var dataset = new ParkPulseProperties.DatasetProperties("", "", 500);
        var freshness = new ParkPulseProperties.FreshnessProperties(10);
        var sync = new ParkPulseProperties.SyncProperties("0 */5 * * * *");
        var search = new ParkPulseProperties.SearchProperties(10000, 50, 2000, 10);
        var cache = new ParkPulseProperties.CacheProperties(false, 30, 200);
        var rateLimit = new ParkPulseProperties.RateLimitProperties(false, 60, 60, 60);
        var props = new ParkPulseProperties(dataset, avail, freshness, sync, search, cache, rateLimit);

        // Each car park upsert runs in its own REQUIRES_NEW transaction (see
        // AvailabilitySyncService Javadoc). A real transaction manager isn't needed here —
        // SimpleTransactionStatus is Spring's lightweight test double, and commit/rollback
        // are no-ops on the mock, which is exactly the behaviour these unit tests need.
        lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());

        syncService = new AvailabilitySyncService(
                availabilityClient, carParkRepository, availabilityRepository, props, transactionManager);
    }

    @Test
    void successfulApiResponse_updatesAvailability() {
        var cpData = makeCarparkData("HE12", "2026-08-26T12:00:00", "31", "105");
        var response = makeResponse(cpData);
        when(availabilityClient.fetchAvailability()).thenReturn(Optional.of(response));
        when(availabilityClient.extractCarparkData(response)).thenReturn(List.of(cpData));
        when(carParkRepository.findByCarParkNo("HE12")).thenReturn(Optional.of(makeCarPark("HE12")));
        when(availabilityRepository.findByCarParkId(any())).thenReturn(Optional.empty());

        var result = syncService.sync();

        assertThat(result.success()).isTrue();
        assertThat(result.updated()).isEqualTo(1);
        assertThat(result.conflicted()).isZero();
        verify(availabilityRepository).save(any(CarParkAvailability.class));
    }

    @Test
    void unknownCarParkNumber_isSkipped() {
        var cpData = makeCarparkData("UNKNOWN99", "2026-08-26T12:00:00", "10", "50");
        var response = makeResponse(cpData);
        when(availabilityClient.fetchAvailability()).thenReturn(Optional.of(response));
        when(availabilityClient.extractCarparkData(response)).thenReturn(List.of(cpData));
        when(carParkRepository.findByCarParkNo("UNKNOWN99")).thenReturn(Optional.empty());

        var result = syncService.sync();

        assertThat(result.success()).isTrue();
        assertThat(result.updated()).isEqualTo(0);
        assertThat(result.skipped()).isEqualTo(1);
        verify(availabilityRepository, never()).save(any());
    }

    @Test
    void apiFailure_preservesExistingData_returnsFail() {
        when(availabilityClient.fetchAvailability()).thenReturn(Optional.empty());
        when(availabilityRepository.markStaleBefore(any())).thenReturn(0);

        var result = syncService.sync();

        assertThat(result.success()).isFalse();
        verify(availabilityRepository, never()).save(any());
    }

    @Test
    void existingAvailability_isUpdatedNotDuplicated() {
        var existing = new CarParkAvailability();
        existing.setLotsAvailable(5);
        existing.setTotalLots(100);
        existing.setLotType("C");
        existing.setObservedAt(Instant.now().minusSeconds(300));
        existing.setLastSuccessfulSyncAt(Instant.now().minusSeconds(300));
        existing.setStale(false);

        var cpData = makeCarparkData("HE12", "2026-08-26T12:00:00", "50", "105");
        var response = makeResponse(cpData);
        when(availabilityClient.fetchAvailability()).thenReturn(Optional.of(response));
        when(availabilityClient.extractCarparkData(response)).thenReturn(List.of(cpData));
        when(carParkRepository.findByCarParkNo("HE12")).thenReturn(Optional.of(makeCarPark("HE12")));
        when(availabilityRepository.findByCarParkId(any())).thenReturn(Optional.of(existing));

        var result = syncService.sync();

        assertThat(result.success()).isTrue();
        // Verify the existing record is updated (not a new one created)
        ArgumentCaptor<CarParkAvailability> captor = ArgumentCaptor.forClass(CarParkAvailability.class);
        verify(availabilityRepository).save(captor.capture());
        assertThat(captor.getValue().getLotsAvailable()).isEqualTo(50);
        assertThat(captor.getValue().isStale()).isFalse();
    }

    @Test
    void staleMarkingAfterFailure_usesBulkUpdate_marksOldRecordsStale() {
        // The bulk UPDATE is delegated entirely to the database; the service just
        // reports whatever row count the repository returns.
        when(availabilityClient.fetchAvailability()).thenReturn(Optional.empty());
        when(availabilityRepository.markStaleBefore(any(Instant.class))).thenReturn(3);

        var result = syncService.sync();

        assertThat(result.success()).isFalse();
        assertThat(result.markedStale()).isEqualTo(3);
        verify(availabilityRepository).markStaleBefore(any(Instant.class));
        // Bulk update must never load the whole table into memory
        verify(availabilityRepository, never()).findAll();
    }

    @Test
    void optimisticLockConflict_duringSave_isSkippedGracefully_doesNotAffectOtherRecords() {
        var cpData1 = makeCarparkData("HE12", "2026-08-26T12:00:00", "31", "105");
        var cpData2 = makeCarparkData("HE13", "2026-08-26T12:00:00", "20", "80");
        var response = makeResponse(cpData1, cpData2);
        when(availabilityClient.fetchAvailability()).thenReturn(Optional.of(response));
        when(availabilityClient.extractCarparkData(response)).thenReturn(List.of(cpData1, cpData2));
        when(carParkRepository.findByCarParkNo("HE12")).thenReturn(Optional.of(makeCarPark("HE12")));
        when(carParkRepository.findByCarParkNo("HE13")).thenReturn(Optional.of(makeCarPark("HE13")));
        when(availabilityRepository.findByCarParkId(any())).thenReturn(Optional.empty());

        // First save loses the optimistic-lock race; second save (a different car park,
        // hence a different transaction/row) succeeds normally.
        when(availabilityRepository.save(any(CarParkAvailability.class)))
                .thenThrow(new OptimisticLockingFailureException("version conflict"))
                .thenAnswer(invocation -> invocation.getArgument(0));

        var result = syncService.sync();

        assertThat(result.success()).isTrue();
        assertThat(result.conflicted()).isEqualTo(1);
        assertThat(result.updated()).isEqualTo(1);
        verify(availabilityRepository, times(2)).save(any(CarParkAvailability.class));
    }

    private AvailabilityApiResponse.CarparkData makeCarparkData(
            String no, String datetime, String avail, String total) {
        var info = new AvailabilityApiResponse.CarparkInfo("C", avail, total);
        return new AvailabilityApiResponse.CarparkData(no, datetime, List.of(info));
    }

    private AvailabilityApiResponse makeResponse(AvailabilityApiResponse.CarparkData... items) {
        var item = new AvailabilityApiResponse.AvailabilityItem("ts", List.of(items));
        return new AvailabilityApiResponse(List.of(item));
    }

    private CarPark makeCarPark(String no) {
        CarPark cp = new CarPark();
        cp.setCarParkNo(no);
        cp.setLatitude(1.3521);
        cp.setLongitude(103.8198);
        return cp;
    }
}
