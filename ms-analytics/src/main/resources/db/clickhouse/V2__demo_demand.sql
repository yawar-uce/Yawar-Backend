-- Fictitious weekly demand (YAW-420), generated to show the forecast while the real history is short. It is the whole
-- of the dataset DEMO for the demand: it never goes through the broker, it is in no other table, and no query of the
-- dataset REAL reads this one.
--
-- One row per week, blood type and component. Generating again writes the same keys: ReplacingMergeTree keeps the last
-- one written, and every query reads the table with FINAL.
CREATE TABLE IF NOT EXISTS demo_demand
(
    week_start   Date,
    blood_type   LowCardinality(String),
    component    LowCardinality(String),
    units        UInt32,
    seed         Int64,
    generated_at DateTime64(3, 'UTC')
)
ENGINE = ReplacingMergeTree(generated_at)
ORDER BY (blood_type, component, week_start);
