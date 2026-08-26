-- V1: Initial schema for car parks and availability

CREATE TABLE car_park (
    id             BIGSERIAL    PRIMARY KEY,
    car_park_no    VARCHAR(20)  NOT NULL UNIQUE,
    address        VARCHAR(255),
    latitude       DOUBLE PRECISION NOT NULL,
    longitude      DOUBLE PRECISION NOT NULL,
    car_park_type  VARCHAR(100),
    parking_system VARCHAR(100),
    short_term_parking VARCHAR(50),
    free_parking   VARCHAR(100),
    night_parking  VARCHAR(10),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_car_park_no ON car_park(car_park_no);
-- Bounding-box pre-filter index
CREATE INDEX idx_car_park_lat_lng ON car_park(latitude, longitude);

CREATE TABLE car_park_availability (
    id                      BIGSERIAL    PRIMARY KEY,
    car_park_id             BIGINT       NOT NULL REFERENCES car_park(id) ON DELETE CASCADE,
    lots_available          INT          NOT NULL DEFAULT 0,
    total_lots              INT          NOT NULL DEFAULT 0,
    lot_type                VARCHAR(10),
    observed_at             TIMESTAMPTZ  NOT NULL,
    last_successful_sync_at TIMESTAMPTZ  NOT NULL,
    is_stale                BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX idx_availability_car_park_id ON car_park_availability(car_park_id);
CREATE INDEX idx_availability_last_sync ON car_park_availability(last_successful_sync_at);
CREATE INDEX idx_availability_stale ON car_park_availability(is_stale);
