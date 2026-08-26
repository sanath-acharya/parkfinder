package com.parkpulse.service;

import com.parkpulse.config.ParkPulseProperties;
import com.parkpulse.entity.CarPark;
import com.parkpulse.external.DatastoreSearchResponse;
import com.parkpulse.repository.CarParkRepository;
import com.parkpulse.util.Svy21Converter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * Imports car park static data from data.gov.sg datastore API.
 *
 * Uses upsert semantics: inserts new parks, updates address/coordinates for existing ones.
 * Safe to run multiple times (idempotent).
 */
@Service
public class CarParkImportService {

    private static final Logger log = LoggerFactory.getLogger(CarParkImportService.class);

    private final RestTemplate datasetRestTemplate;
    private final CarParkRepository carParkRepository;
    private final Svy21Converter svy21Converter;
    private final ParkPulseProperties properties;

    public CarParkImportService(
            RestTemplate datasetRestTemplate,
            CarParkRepository carParkRepository,
            Svy21Converter svy21Converter,
            ParkPulseProperties properties) {
        this.datasetRestTemplate = datasetRestTemplate;
        this.carParkRepository = carParkRepository;
        this.svy21Converter = svy21Converter;
        this.properties = properties;
    }

    /**
     * Loads all car parks from the static dataset, performing coordinate transformation.
     */
    @Transactional
    public ImportResult importAll() {
        log.info("Starting car park data import");
        int pageSize = properties.dataset().pageSize();
        int offset = 0;
        int imported = 0;
        int updated = 0;
        int skipped = 0;

        while (true) {
            String url = buildUrl(offset, pageSize);
            DatastoreSearchResponse response;
            try {
                response = datasetRestTemplate.getForObject(url, DatastoreSearchResponse.class);
            } catch (Exception e) {
                log.error("Failed to fetch dataset at offset {}: {}", offset, e.getMessage());
                break;
            }

            if (response == null || !response.success() || response.result() == null) {
                log.error("Invalid response from dataset API at offset {}", offset);
                break;
            }

            List<DatastoreSearchResponse.CarParkRecord> records = response.result().records();
            if (records == null || records.isEmpty()) {
                break; // No more records
            }

            for (DatastoreSearchResponse.CarParkRecord record : records) {
                try {
                    var result = processRecord(record);
                    if (result == RecordResult.INSERTED) imported++;
                    else if (result == RecordResult.UPDATED) updated++;
                    else skipped++;
                } catch (Exception e) {
                    log.warn("Skipping malformed record {}: {}", record.carParkNo(), e.getMessage());
                    skipped++;
                }
            }

            log.debug("Processed {} records at offset {}", records.size(), offset);

            if (records.size() < pageSize) {
                break; // Last page
            }
            offset += pageSize;
        }

        log.info("Car park import complete: {} inserted, {} updated, {} skipped",
                imported, updated, skipped);
        return new ImportResult(imported, updated, skipped);
    }

    private RecordResult processRecord(DatastoreSearchResponse.CarParkRecord record) {
        if (isBlank(record.carParkNo())) {
            throw new IllegalArgumentException("Missing car_park_no");
        }
        if (isBlank(record.xCoord()) || isBlank(record.yCoord())) {
            throw new IllegalArgumentException("Missing coordinates for " + record.carParkNo());
        }

        double x = parseCoord(record.xCoord(), "x_coord", record.carParkNo());
        double y = parseCoord(record.yCoord(), "y_coord", record.carParkNo());

        Svy21Converter.LatLng latLng = svy21Converter.toWgs84(x, y);

        var existing = carParkRepository.findByCarParkNo(record.carParkNo().trim());
        if (existing.isPresent()) {
            CarPark cp = existing.get();
            cp.setAddress(trimOrNull(record.address()));
            cp.setLatitude(latLng.latitude());
            cp.setLongitude(latLng.longitude());
            cp.setCarParkType(trimOrNull(record.carParkType()));
            cp.setParkingSystem(trimOrNull(record.typeOfParkingSystem()));
            cp.setShortTermParking(trimOrNull(record.shortTermParking()));
            cp.setFreeParking(trimOrNull(record.freeParking()));
            cp.setNightParking(trimOrNull(record.nightParking()));
            carParkRepository.save(cp);
            return RecordResult.UPDATED;
        } else {
            CarPark cp = new CarPark();
            cp.setCarParkNo(record.carParkNo().trim());
            cp.setAddress(trimOrNull(record.address()));
            cp.setLatitude(latLng.latitude());
            cp.setLongitude(latLng.longitude());
            cp.setCarParkType(trimOrNull(record.carParkType()));
            cp.setParkingSystem(trimOrNull(record.typeOfParkingSystem()));
            cp.setShortTermParking(trimOrNull(record.shortTermParking()));
            cp.setFreeParking(trimOrNull(record.freeParking()));
            cp.setNightParking(trimOrNull(record.nightParking()));
            carParkRepository.save(cp);
            return RecordResult.INSERTED;
        }
    }

    private String buildUrl(int offset, int limit) {
        return UriComponentsBuilder.fromHttpUrl(properties.dataset().url())
                .queryParam("resource_id", properties.dataset().resourceId())
                .queryParam("limit", limit)
                .queryParam("offset", offset)
                .toUriString();
    }

    private double parseCoord(String value, String field, String cpNo) {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "Invalid %s '%s' for %s".formatted(field, value, cpNo));
        }
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private String trimOrNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private enum RecordResult { INSERTED, UPDATED, SKIPPED }

    public record ImportResult(int inserted, int updated, int skipped) {}
}
