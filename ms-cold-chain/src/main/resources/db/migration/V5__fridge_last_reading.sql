-- The latest reading of each fridge (YAW-244, dashboard). The list and the status of a fridge need its last reading;
-- looking it up in the hypertable (ORDER BY ts DESC LIMIT 1 per fridge) probes every chunk, newest first, for a fridge
-- that has been silent for days, so the cost of a dashboard page would grow with the age of the quietest sensor. One
-- row per fridge, written by the ingestion in the transaction that stores the readings (never moved back by an older
-- reading), makes it a primary-key lookup whatever the age. The hypertable stays the source of truth: this row can
-- always be rebuilt from it.
CREATE TABLE fridge_last_reading (
    fridge_id   UUID PRIMARY KEY REFERENCES fridge (id),
    ts          TIMESTAMPTZ      NOT NULL,
    temperature DOUBLE PRECISION NOT NULL
);

-- Rows that exist already: one pass, one index lookup per fridge (the number of fridges is small and this runs once).
INSERT INTO fridge_last_reading (fridge_id, ts, temperature)
SELECT f.id, lr.ts, lr.temperature
FROM fridge f
JOIN LATERAL (SELECT r.ts, r.temperature FROM reading r WHERE r.sensor_id = f.id ORDER BY r.ts DESC LIMIT 1) lr
    ON true;

-- "Started in the last 24 hours" of the dashboard summary, across fridges.
CREATE INDEX ix_excursion_started ON excursion (started_at DESC);
