-- ShedLock's coordination table: ensures only one instance runs a given @SchedulerLock
-- job at a time when this application is scaled to multiple instances. Schema per
-- https://github.com/lukas-krecan/ShedLock#configure-lockprovider.
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
);
