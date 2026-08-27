package com.parkpulse.service;

import com.parkpulse.client.AvailabilityClient;
import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import com.parkpulse.external.AvailabilityApiResponse;
import com.parkpulse.repository.CarParkAvailabilityRepository;
import com.parkpulse.repository.CarParkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;

/**
 * Synchronises live availability from data.gov.sg into the local database.
 *
 * Design decisions:
 * - The API returns a FULL snapshot on every call (not a delta).
 * - On success: upsert all carpark availability records, mark fresh, update timestamps.
 * - On failure: preserve last known data, mark stale if beyond threshold.
 * - Car parks in the availability API but not in our static data are silently skipped
 *   (they would lack coordinates and cannot be used for proximity search).
 *
 * Transaction boundary: each car park's upsert runs in its OWN transaction
 * (REQUIRES_NEW), not one giant transaction for the whole sync. This is deliberate:
 * - Isolation: an optimistic-lock conflict (two writers racing on the same row) only
 *   ever rolls back the single record involved. A shared transaction would risk the
 *   whole batch being rolled back, or an inconsistent persistence-context state, once
 *   any one record's flush fails.
 * - Partial progress: the external snapshot has ~2,000 entries; if the process is
 *   interrupted midway, already-committed records stay committed instead of being lost.
 * - Isolation level: PostgreSQL's default READ COMMITTED is sufficient here — each
 *   per-record transaction reads and writes exactly one row, so no cross-row
 *   consistency guarantee is needed, and the whole system already treats availability
 *   as eventually consistent.
 */
@Service
public class AvailabilitySyncService {

    private static final Logger log = LoggerFactory.getLogger(AvailabilitySyncService.class);
    private static final DateTimeFormatter OBSERVED_AT_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final AvailabilityClient availabilityClient;
    private final CarParkRepository carParkRepository;
    private final CarParkAvailabilityRepository availabilityRepository;
    private final ParkPulseProperties properties;
    private final TransactionTemplate requiresNewTransactionTemplate;

    public AvailabilitySyncService(
            AvailabilityClient availabilityClient,
            CarParkRepository carParkRepository,
            CarParkAvailabilityRepository availabilityRepository,
            ParkPulseProperties properties,
            PlatformTransactionManager transactionManager) {
        this.availabilityClient = availabilityClient;
        this.carParkRepository = carParkRepository;
        this.availabilityRepository = availabilityRepository;
        this.properties = properties;
        this.requiresNewTransactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Fetches live data and reconciles with stored availability.
     * Called by the scheduler and also available for manual triggering.
     *
     * Not itself @Transactional: each record is committed independently (see class
     * Javadoc), and {@link #markStaleRecords()} manages its own transaction via the
     * repository's bulk update method.
     */
    public SyncResult sync() {
        log.info("Starting availability synchronisation");

        Optional<AvailabilityApiResponse> responseOpt = availabilityClient.fetchAvailability();

        if (responseOpt.isEmpty()) {
            log.warn("Availability sync failed: no data from API. Marking stale records.");
            int marked = markStaleRecords();
            return SyncResult.failure(marked);
        }

        List<AvailabilityApiResponse.CarparkData> carparkDataList =
                availabilityClient.extractCarparkData(responseOpt.get());

        if (carparkDataList.isEmpty()) {
            log.warn("Availability API returned no carpark_data entries");
            return SyncResult.failure(0);
        }

        Instant syncTime = Instant.now();
        int updated = 0;
        int skipped = 0;
        int conflicted = 0;

        for (AvailabilityApiResponse.CarparkData carparkData : carparkDataList) {
            try {
                boolean processed = Boolean.TRUE.equals(requiresNewTransactionTemplate.execute(
                        status -> processCarparkAvailability(carparkData, syncTime)));
                if (processed) updated++;
                else skipped++;
            } catch (OptimisticLockingFailureException e) {
                // Another writer (e.g. a manual sync overlapping the scheduled one) updated
                // this row first. The data is an idempotent snapshot, so we simply skip this
                // record for the current run rather than retry: the next scheduled sync will
                // overwrite it with fresh data within minutes. Because each record has its own
                // transaction, this failure affects only this one row — every other car park
                // processed in this run remains committed.
                log.warn("Optimistic lock conflict updating availability for {}, will retry on next sync: {}",
                        carparkData.carparkNumber(), e.getMessage());
                conflicted++;
            } catch (Exception e) {
                log.warn("Failed to process availability for {}: {}", carparkData.carparkNumber(), e.getMessage());
                skipped++;
            }
        }

        log.info("Availability sync complete: {} updated, {} skipped (unknown car parks or malformed), {} conflicted (optimistic lock)",
                updated, skipped, conflicted);
        return SyncResult.success(updated, skipped, conflicted);
    }

    private boolean processCarparkAvailability(
            AvailabilityApiResponse.CarparkData data, Instant syncTime) {

        Optional<CarPark> carParkOpt = carParkRepository.findByCarParkNo(data.carparkNumber());
        if (carParkOpt.isEmpty()) {
            // Car park exists in live API but not in our static dataset — skip
            return false;
        }

        CarPark carPark = carParkOpt.get();
        Instant observedAt = parseObservedAt(data.updateDatetime(), syncTime);

        // Sum all lot types (C=Car, H=Heavy vehicle, Y=Motorcycle, etc.)
        int totalAvailable = 0;
        int totalLots = 0;
        String primaryLotType = "C"; // default

        if (data.carparkInfo() != null && !data.carparkInfo().isEmpty()) {
            // Use the C (car) lot type if present; otherwise sum all
            var carLots = data.carparkInfo().stream()
                    .filter(info -> "C".equals(info.lotType()))
                    .findFirst();

            if (carLots.isPresent()) {
                totalAvailable = parseLots(carLots.get().lotsAvailable());
                totalLots = parseLots(carLots.get().totalLots());
                primaryLotType = "C";
            } else {
                // Fall back to first available type
                var first = data.carparkInfo().getFirst();
                totalAvailable = parseLots(first.lotsAvailable());
                totalLots = parseLots(first.totalLots());
                primaryLotType = first.lotType() != null ? first.lotType() : "C";
            }
        }

        Optional<CarParkAvailability> existingOpt =
                availabilityRepository.findByCarParkId(carPark.getId());

        CarParkAvailability avail = existingOpt.orElseGet(CarParkAvailability::new);
        avail.setCarPark(carPark);
        avail.setLotsAvailable(totalAvailable);
        avail.setTotalLots(totalLots);
        avail.setLotType(primaryLotType);
        avail.setObservedAt(observedAt);
        avail.setLastSuccessfulSyncAt(syncTime);
        avail.setStale(false);

        // save() flushes within this REQUIRES_NEW transaction; a concurrent writer that
        // already advanced the @Version column surfaces as OptimisticLockingFailureException
        // here, caught by the caller in sync().
        availabilityRepository.save(avail);
        return true;
    }

    /**
     * Marks all non-stale, sufficiently old records as stale via a single database-side
     * bulk UPDATE. See {@link CarParkAvailabilityRepository#markStaleBefore} for the
     * rationale versus loading all rows and saving them one by one.
     */
    @Transactional
    int markStaleRecords() {
        Instant staleThreshold = Instant.now()
                .minus(properties.freshness().staleAfterDuration());
        return availabilityRepository.markStaleBefore(staleThreshold);
    }

    private Instant parseObservedAt(String updateDatetime, Instant fallback) {
        if (updateDatetime == null || updateDatetime.isBlank()) {
            return fallback;
        }
        try {
            LocalDateTime ldt = LocalDateTime.parse(updateDatetime, OBSERVED_AT_FORMATTER);
            // The API uses SGT (UTC+8); convert to UTC
            return ldt.atZone(ZoneId.of("Asia/Singapore")).toInstant();
        } catch (DateTimeParseException e) {
            log.debug("Cannot parse update_datetime '{}', using sync time", updateDatetime);
            return fallback;
        }
    }

    private int parseLots(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public record SyncResult(boolean success, int updated, int skipped, int markedStale, int conflicted) {
        static SyncResult success(int updated, int skipped, int conflicted) {
            return new SyncResult(true, updated, skipped, 0, conflicted);
        }
        static SyncResult failure(int markedStale) {
            return new SyncResult(false, 0, 0, markedStale, 0);
        }
    }
}
