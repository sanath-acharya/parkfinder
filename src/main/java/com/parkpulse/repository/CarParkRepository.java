package com.parkpulse.repository;

import com.parkpulse.entity.CarPark;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CarParkRepository extends JpaRepository<CarPark, Long> {

    Optional<CarPark> findByCarParkNo(String carParkNo);

    /**
     * Single car park lookup with availability eagerly fetched (avoids N+1 / lazy-init
     * exceptions outside the transaction) for {@code GET /api/v1/carparks/{carParkId}}.
     */
    @Query("""
            SELECT cp FROM CarPark cp
            LEFT JOIN FETCH cp.availability a
            WHERE cp.carParkNo = :carParkNo
            """)
    Optional<CarPark> findByCarParkNoWithAvailability(@Param("carParkNo") String carParkNo);

    /**
     * Bounding-box pre-filter to reduce candidates before Haversine calculation.
     * Fetches car parks with their availability in one query to avoid N+1.
     */
    @Query("""
            SELECT cp FROM CarPark cp
            LEFT JOIN FETCH cp.availability a
            WHERE cp.latitude  BETWEEN :minLat AND :maxLat
              AND cp.longitude BETWEEN :minLng AND :maxLng
            """)
    List<CarPark> findWithinBoundingBox(
            @Param("minLat") double minLat,
            @Param("maxLat") double maxLat,
            @Param("minLng") double minLng,
            @Param("maxLng") double maxLng
    );
}
