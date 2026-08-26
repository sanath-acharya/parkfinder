package com.parkpulse.repository;

import com.parkpulse.entity.CarParkAvailability;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CarParkAvailabilityRepository extends JpaRepository<CarParkAvailability, Long> {

    Optional<CarParkAvailability> findByCarParkId(Long carParkId);
}
