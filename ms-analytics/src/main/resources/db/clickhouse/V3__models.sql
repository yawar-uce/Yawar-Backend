-- The forecast models (YAW-421). ClickHouse has no UPDATE worth the name here: a change of state is a new row with a
-- higher `revision`, and ReplacingMergeTree keeps the highest one. Every query reads these tables with FINAL.

-- One row per model version. `model` is the trained model as JSON: per series, its method, parameters, weeks used,
-- errors and forecast. revision: 1 as it was created (CURRENT or REJECTED), 2 once REPLACED.
CREATE TABLE IF NOT EXISTS model_versions
(
    dataset    LowCardinality(String),
    version    UInt32,
    status     LowCardinality(String),
    revision   UInt8,
    trained_at DateTime64(3, 'UTC'),
    run_id     String,
    model      String
)
ENGINE = ReplacingMergeTree(revision)
ORDER BY (dataset, version);

-- What the current model of each dataset says today: one row per dataset, the last one computed.
CREATE TABLE IF NOT EXISTS forecasts
(
    dataset       LowCardinality(String),
    model_version UInt32,
    trained_at    DateTime64(3, 'UTC'),
    computed_at   DateTime64(3, 'UTC'),
    model         String
)
ENGINE = ReplacingMergeTree(computed_at)
ORDER BY dataset;

-- One row per training run. revision: 1 QUEUED, 2 RUNNING, 3 SUCCEEDED or FAILED.
CREATE TABLE IF NOT EXISTS training_runs
(
    id            String,
    dataset       LowCardinality(String),
    trigger       LowCardinality(String),
    status        LowCardinality(String),
    revision      UInt8,
    requested_at  DateTime64(3, 'UTC'),
    started_at    Nullable(DateTime64(3, 'UTC')),
    finished_at   Nullable(DateTime64(3, 'UTC')),
    outcome       Nullable(String),
    model_version Nullable(UInt32),
    error_code    Nullable(String)
)
ENGINE = ReplacingMergeTree(revision)
ORDER BY id;
