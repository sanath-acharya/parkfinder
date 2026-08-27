package com.parkpulse.config;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * Multi-instance scheduler safety: without this, running more than one ParkPulse
 * instance would mean every instance independently polls the (rate-limited) external
 * availability API on the same cron schedule, multiplying load on that API for no
 * benefit and increasing the chance of hitting its rate limit.
 * <p>
 * ShedLock, backed by a row in the existing PostgreSQL database (see the {@code
 * shedlock} table, migration V3), was chosen over a dedicated coordination service
 * (e.g. ZooKeeper, Redis-based leader election) because it requires no new
 * infrastructure, is simple to reason about, and this application already has exactly
 * one scheduled job — the added-complexity/benefit trade-off of a fully-fledged
 * distributed lock service is not justified here.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "4m")
public class SchedulerLockConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(
                JdbcTemplateLockProvider.Configuration.builder()
                        .withJdbcTemplate(new JdbcTemplate(dataSource))
                        // Use the database's clock (not each app instance's local clock) to
                        // decide lock expiry, so instance clock skew can never cause two
                        // instances to believe they both hold the lock.
                        .usingDbTime()
                        .build());
    }
}
