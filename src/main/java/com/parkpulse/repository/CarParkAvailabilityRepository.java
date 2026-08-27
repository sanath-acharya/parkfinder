package com.parkpulse.repository;

import com.parkpulse.entity.CarParkAvailability;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface CarParkAvailabilityRepository extends JpaRepository<CarParkAvailability, Long> {

    Optional<CarParkAvailability> findByCarParkId(Long carParkId);

    /**
     * Marks all not-yet-stale availability rows whose last successful sync predates the
     * given threshold as stale, in a single database-side bulk UPDATE.
     *
     * This intentionally avoids {@code findAll()} + per-entity save():
     * - Loading the whole table into the persistence context only to flip one boolean
     *   does not scale past a few thousand rows, and defeats the purpose of a stale sweep.
     * - A bulk UPDATE runs as one statement, uses the existing
     *   {@code idx_availability_stale}/{@code idx_availability_last_sync} indexes, and never
     *   materialises entities, so memory use is O(1) regardless of table size.
     * - {@code is_stale = false} in the WHERE clause means already-stale rows are skipped
     *   by the index/predicate rather than rewritten, keeping the write volume minimal.
     */
    @Modifying
    @Query("""
            UPDATE CarParkAvailability a
               SET a.stale = true, a.updatedAt = CURRENT_TIMESTAMP
             WHERE a.stale = false
               AND a.lastSuccessfulSyncAt < :threshold
            """)
    int markStaleBefore(@Param("threshold") Instant threshold);
}

