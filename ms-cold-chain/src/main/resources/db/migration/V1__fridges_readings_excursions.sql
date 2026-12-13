-- ms-cold-chain base schema (YAW-241, YAW-DOC-07 §7.3.5, ADR-049). coldchain_db runs on TimescaleDB.
-- The outbox and inbox tables come from yawar-platform (classpath:db/yawar-platform, V0_1).

-- The timescaledb image creates the extension in template1 and in POSTGRES_DB, so this is a no-op there (the
-- application role is not a superuser); on any other PostgreSQL 16 with the package installed it creates it.
CREATE EXTENSION IF NOT EXISTS timescaledb;

-- A refrigerator (or cold-chain component) and its acceptable range. Sensor and fridge are 1:1 (ADR-049), so the
-- sensor id of a reading is the fridge id. location_id is a donation point or hospital id (foreign data: no FK).
CREATE TABLE fridge (
    id          UUID PRIMARY KEY,
    location_id UUID             NOT NULL,
    component   TEXT             NOT NULL,
    temp_min    DOUBLE PRECISION NOT NULL,
    temp_max    DOUBLE PRECISION NOT NULL,
    CONSTRAINT ck_fridge_range CHECK (temp_min < temp_max)
);

CREATE INDEX ix_fridge_location ON fridge (location_id);

-- Temperature readings, one hypertable chunk per day. PK (sensor_id, ts) with INSERT ... ON CONFLICT DO NOTHING
-- absorbs the duplicates of an at-least-once pipeline (MQTT redelivery, Kafka replay). No foreign key to fridge: the
-- ingestion path must not pay a lookup per reading, and readings of an unknown sensor are the processor's decision.
CREATE TABLE reading (
    sensor_id   UUID             NOT NULL,
    ts          TIMESTAMPTZ      NOT NULL,
    temperature DOUBLE PRECISION NOT NULL,
    PRIMARY KEY (sensor_id, ts)
);

SELECT create_hypertable('reading', by_range('ts', INTERVAL '1 day'));

ALTER TABLE reading SET (
    timescaledb.compress,
    timescaledb.compress_segmentby = 'sensor_id',
    timescaledb.compress_orderby = 'ts DESC'
);
SELECT add_compression_policy('reading', INTERVAL '7 days');

-- A period outside the fridge's range. At most one OPEN excursion per fridge, even if two consumers detect it.
CREATE TABLE excursion (
    id         UUID PRIMARY KEY,
    fridge_id  UUID        NOT NULL REFERENCES fridge (id),
    started_at TIMESTAMPTZ NOT NULL,
    ended_at   TIMESTAMPTZ,
    status     TEXT        NOT NULL,
    CONSTRAINT ck_excursion_status CHECK (status IN ('OPEN', 'CLOSED')),
    CONSTRAINT ck_excursion_end CHECK ((status = 'OPEN') = (ended_at IS NULL)),
    CONSTRAINT ck_excursion_order CHECK (ended_at IS NULL OR ended_at >= started_at)
);

CREATE UNIQUE INDEX ux_excursion_open_per_fridge ON excursion (fridge_id) WHERE status = 'OPEN';
CREATE INDEX ix_excursion_fridge_started ON excursion (fridge_id, started_at DESC);
