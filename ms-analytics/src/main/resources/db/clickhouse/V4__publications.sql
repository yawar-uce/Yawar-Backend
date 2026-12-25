-- What the service has to publish (YAW-421). ClickHouse has no transactions, so there is no transactional outbox: a
-- message is written here first, with an id computed from what it says, and a relay publishes it and marks it.
-- A message that is written again has the same id and stays one row. Every query reads this table with FINAL.

-- revision: 1 as it was written (published_at null), 2 once the broker confirmed it.
CREATE TABLE IF NOT EXISTS publications
(
    event_id          String,
    event_type        LowCardinality(String),
    aggregate_id      String,
    aggregate_version UInt32,
    occurred_at       DateTime64(3, 'UTC'),
    correlation_id    String,
    payload           String,
    published_at      Nullable(DateTime64(3, 'UTC')),
    revision          UInt8
)
ENGINE = ReplacingMergeTree(revision)
ORDER BY event_id;
