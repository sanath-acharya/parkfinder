package com.parkpulse.scheduler;

import com.parkpulse.service.AvailabilitySyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled trigger for live availability refresh.
 * Delegates all business logic to AvailabilitySyncService.
 */
@Component
public class AvailabilitySyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(AvailabilitySyncScheduler.class);

    private final AvailabilitySyncService syncService;

    public AvailabilitySyncScheduler(AvailabilitySyncService syncService) {
        this.syncService = syncService;
    }

    @Scheduled(cron = "${parkpulse.carpark.sync.cron:0 */5 * * * *}")
    public void syncAvailability() {
        log.debug("Scheduled availability sync triggered");
        try {
            var result = syncService.sync();
            if (result.success()) {
                log.info("Scheduled sync completed: {} updated, {} skipped",
                        result.updated(), result.skipped());
            } else {
                log.warn("Scheduled sync failed: {} records marked stale", result.markedStale());
            }
        } catch (Exception e) {
            log.error("Unexpected error during scheduled availability sync", e);
        }
    }
}
