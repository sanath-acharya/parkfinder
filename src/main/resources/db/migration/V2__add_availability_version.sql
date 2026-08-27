-- V2: Add optimistic locking version column to car_park_availability.
--
-- The availability sync flow performs a read-then-write (find existing row by
-- car_park_id, mutate, save). Under concurrent scheduler runs (e.g. a manual
-- sync triggered while the scheduled sync is in flight, or during a future
-- multi-instance deployment race before ShedLock acquires its lock) two
-- transactions could otherwise read the same row and blindly overwrite each
-- other's write (a "lost update"). JPA's @Version optimistic locking detects
-- this: the second writer's UPDATE ... WHERE id = ? AND version = ? affects
-- zero rows, Hibernate throws OptimisticLockException, and the caller can
-- safely skip that single record (the data is an idempotent snapshot — the
-- next scheduled sync a few minutes later will simply overwrite it again).
ALTER TABLE car_park_availability
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
