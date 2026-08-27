package com.parkpulse.service;

import com.parkpulse.dto.CarParkDetailDto;
import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import com.parkpulse.exception.CarParkNotFoundException;
import com.parkpulse.repository.CarParkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Direct car-park-by-ID lookups. Kept separate from {@link NearbySearchService}
 * (proximity search + caching) to preserve single responsibility: this service has no
 * distance calculation, no cache-aside layer, and different inclusion rules (a car park
 * with no/stale availability is still returned here, whereas nearby search excludes it).
 */
@Service
public class CarParkDetailService {

    private final CarParkRepository carParkRepository;

    public CarParkDetailService(CarParkRepository carParkRepository) {
        this.carParkRepository = carParkRepository;
    }

    @Transactional(readOnly = true)
    public CarParkDetailDto findByCarParkId(String carParkId) {
        CarPark cp = carParkRepository.findByCarParkNoWithAvailability(carParkId)
                .orElseThrow(() -> new CarParkNotFoundException(carParkId));
        return toDto(cp);
    }

    private CarParkDetailDto toDto(CarPark cp) {
        CarParkAvailability avail = cp.getAvailability();
        return new CarParkDetailDto(
                cp.getCarParkNo(),
                cp.getAddress(),
                cp.getLatitude(),
                cp.getLongitude(),
                avail != null ? avail.getLotsAvailable() : null,
                avail != null ? avail.getTotalLots() : null,
                avail != null ? avail.getLotType() : null,
                avail != null ? avail.getObservedAt() : null,
                avail != null ? avail.isStale() : null
        );
    }
}
