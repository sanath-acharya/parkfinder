package com.parkpulse.repository;

import com.parkpulse.entity.CarPark;
import com.parkpulse.entity.CarParkAvailability;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Testcontainers(disabledWithoutDocker = true)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class CarParkRepositoryIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("parkpulse_test")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void registerDataSource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired
    private CarParkRepository carParkRepository;

    @Autowired
    private CarParkAvailabilityRepository availabilityRepository;

    @Test
    void saveAndFindByCarParkNo() {
        CarPark cp = makeCarPark("TEST01", 1.3521, 103.8198);
        carParkRepository.save(cp);

        Optional<CarPark> found = carParkRepository.findByCarParkNo("TEST01");
        assertThat(found).isPresent();
        assertThat(found.get().getAddress()).isEqualTo("Test Address");
    }

    @Test
    void saveCarPark_duplicateCarParkNo_throwsException() {
        CarPark cp1 = makeCarPark("DUPL01", 1.3521, 103.8198);
        CarPark cp2 = makeCarPark("DUPL01", 1.3530, 103.8200);
        carParkRepository.save(cp1);

        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> carParkRepository.saveAndFlush(cp2));
    }

    @Test
    void findWithinBoundingBox_returnsCarParksInBox() {
        CarPark inside = makeCarPark("INSIDE", 1.3521, 103.8198);
        CarPark outside = makeCarPark("OUTSIDE", 1.5000, 104.0000);
        carParkRepository.saveAll(List.of(inside, outside));

        List<CarPark> results = carParkRepository.findWithinBoundingBox(
                1.30, 1.40, 103.80, 103.85);

        assertThat(results).extracting(CarPark::getCarParkNo).contains("INSIDE");
        assertThat(results).extracting(CarPark::getCarParkNo).doesNotContain("OUTSIDE");
    }

    @Test
    void availability_savedAndLinkedToCarPark() {
        CarPark cp = makeCarPark("AVAIL01", 1.3521, 103.8198);
        carParkRepository.save(cp);

        CarParkAvailability avail = new CarParkAvailability();
        avail.setCarPark(cp);
        avail.setLotsAvailable(42);
        avail.setTotalLots(100);
        avail.setLotType("C");
        avail.setObservedAt(Instant.now());
        avail.setLastSuccessfulSyncAt(Instant.now());
        avail.setStale(false);
        availabilityRepository.save(avail);

        Optional<CarParkAvailability> found = availabilityRepository.findByCarParkId(cp.getId());
        assertThat(found).isPresent();
        assertThat(found.get().getLotsAvailable()).isEqualTo(42);
    }

    @Test
    void findWithinBoundingBox_fetchesAvailabilityInJoin() {
        CarPark cp = makeCarPark("JOINFETCH", 1.3521, 103.8198);
        carParkRepository.save(cp);

        CarParkAvailability avail = new CarParkAvailability();
        avail.setCarPark(cp);
        avail.setLotsAvailable(10);
        avail.setTotalLots(50);
        avail.setLotType("C");
        avail.setObservedAt(Instant.now());
        avail.setLastSuccessfulSyncAt(Instant.now());
        avail.setStale(false);
        availabilityRepository.save(avail);

        List<CarPark> results = carParkRepository.findWithinBoundingBox(
                1.30, 1.40, 103.80, 103.85);

        assertThat(results).hasSize(1);
        // Availability should be loaded (no lazy-init exception)
        assertThat(results.getFirst().getAvailability()).isNotNull();
        assertThat(results.getFirst().getAvailability().getLotsAvailable()).isEqualTo(10);
    }

    private CarPark makeCarPark(String no, double lat, double lon) {
        CarPark cp = new CarPark();
        cp.setCarParkNo(no);
        cp.setAddress("Test Address");
        cp.setLatitude(lat);
        cp.setLongitude(lon);
        return cp;
    }
}
