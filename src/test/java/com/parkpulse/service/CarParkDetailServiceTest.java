package com.parkpulse.service;

import com.parkpulse.dto.CarParkDetailDto;
import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import com.parkpulse.exception.CarParkNotFoundException;
import com.parkpulse.repository.CarParkRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CarParkDetailServiceTest {

    @Mock
    private CarParkRepository carParkRepository;

    private CarParkDetailService service;

    @Test
    void findByCarParkId_withAvailability_returnsPopulatedDetails() {
        service = new CarParkDetailService(carParkRepository);
        CarPark cp = new CarPark();
        cp.setCarParkNo("HE12");
        cp.setAddress("BLK 5 JALAN BESAR");
        cp.setLatitude(1.3522);
        cp.setLongitude(103.8200);

        CarParkAvailability avail = new CarParkAvailability();
        avail.setCarPark(cp);
        avail.setLotsAvailable(31);
        avail.setTotalLots(105);
        avail.setLotType("C");
        Instant observedAt = Instant.now();
        avail.setObservedAt(observedAt);
        avail.setStale(false);
        cp.setAvailability(avail);

        when(carParkRepository.findByCarParkNoWithAvailability("HE12")).thenReturn(Optional.of(cp));

        CarParkDetailDto dto = service.findByCarParkId("HE12");

        assertThat(dto.carParkId()).isEqualTo("HE12");
        assertThat(dto.address()).isEqualTo("BLK 5 JALAN BESAR");
        assertThat(dto.availableLots()).isEqualTo(31);
        assertThat(dto.totalLots()).isEqualTo(105);
        assertThat(dto.lotType()).isEqualTo("C");
        assertThat(dto.availabilityObservedAt()).isEqualTo(observedAt);
        assertThat(dto.stale()).isFalse();
    }

    @Test
    void findByCarParkId_withoutAvailability_returnsNullAvailabilityFields() {
        service = new CarParkDetailService(carParkRepository);
        CarPark cp = new CarPark();
        cp.setCarParkNo("NOAVAIL");
        cp.setAddress("Some address");
        cp.setLatitude(1.35);
        cp.setLongitude(103.82);

        when(carParkRepository.findByCarParkNoWithAvailability("NOAVAIL")).thenReturn(Optional.of(cp));

        CarParkDetailDto dto = service.findByCarParkId("NOAVAIL");

        assertThat(dto.carParkId()).isEqualTo("NOAVAIL");
        assertThat(dto.availableLots()).isNull();
        assertThat(dto.totalLots()).isNull();
        assertThat(dto.lotType()).isNull();
        assertThat(dto.availabilityObservedAt()).isNull();
        assertThat(dto.stale()).isNull();
    }

    @Test
    void findByCarParkId_notFound_throwsCarParkNotFoundException() {
        service = new CarParkDetailService(carParkRepository);
        when(carParkRepository.findByCarParkNoWithAvailability("UNKNOWN")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findByCarParkId("UNKNOWN"))
                .isInstanceOf(CarParkNotFoundException.class)
                .hasMessageContaining("UNKNOWN");
    }
}
