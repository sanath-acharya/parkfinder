package com.parkpulse.scheduler;

import com.parkpulse.service.AvailabilitySyncService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled trigger for live availability refresh.
 * Delegates all business logic to AvailabilitySyncService.
 * <p>
 * {@code @SchedulerLock} (see {@code SchedulerLockConfig}) ensures that if this
 * application is ever scaled to multiple instances, only one of them actually runs the
 * sync on a given schedule tick — the others skip it. {@code lockAtMostFor} is set
 * below the 5-minute cron interval so a crashed instance's lock is never held long
 * enough to block the *next* tick's run on a healthy instance.
 */
@Component
public class AvailabilitySyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(AvailabilitySyncScheduler.class);

    private final AvailabilitySyncService syncService;

    public AvailabilitySyncScheduler(AvailabilitySyncService syncService) {
        this.syncService = syncService;
    }

    @Scheduled(cron = "${parkpulse.carpark.sync.cron:0 */5 * * * *}")
    @SchedulerLock(name = "availabilitySync", lockAtLeastFor = "PT10S", lockAtMostFor = "PT4M")
    public void syncAvailability() {
        log.debug("Scheduled availability sync triggered");
        try {
            var result = syncService.sync();
            if (result.success()) {
                log.info("Scheduled sync completed: {} updated, {} skipped, {} conflicted",
                        result.updated(), result.skipped(), result.conflicted());
            } else {
                log.warn("Scheduled sync failed: {} records marked stale", result.markedStale());
            }
        } catch (Exception e) {
            log.error("Unexpected error during scheduled availability sync", e);
        }
    }
}
