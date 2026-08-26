package com.parkpulse.config;

import com.parkpulse.service.AvailabilitySyncService;
import com.parkpulse.service.CarParkImportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Runs on application startup:
 * 1. Imports static car park data (idempotent upsert).
 * 2. Triggers an immediate availability sync so the API has data from the start.
 */
@Component
public class StartupDataLoader implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupDataLoader.class);

    private final CarParkImportService importService;
    private final AvailabilitySyncService syncService;

    public StartupDataLoader(CarParkImportService importService,
                              AvailabilitySyncService syncService) {
        this.importService = importService;
        this.syncService = syncService;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("=== ParkPulse startup data load ===");

        try {
            var importResult = importService.importAll();
            log.info("Car park import: {} inserted, {} updated, {} skipped",
                    importResult.inserted(), importResult.updated(), importResult.skipped());
        } catch (Exception e) {
            log.error("Car park import failed on startup: {}", e.getMessage(), e);
        }

        try {
            var syncResult = syncService.sync();
            if (syncResult.success()) {
                log.info("Initial availability sync: {} car parks updated", syncResult.updated());
            } else {
                log.warn("Initial availability sync failed; will retry on next schedule.");
            }
        } catch (Exception e) {
            log.error("Initial availability sync failed on startup: {}", e.getMessage(), e);
        }

        log.info("=== ParkPulse startup complete ===");
    }
}
