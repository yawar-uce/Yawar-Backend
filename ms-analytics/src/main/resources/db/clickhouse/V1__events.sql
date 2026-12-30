-- The history of the network (YAW-418): one row per event of another service, with its envelope and, of its payload,
-- only the members allowed for its type (AllowedFields), as JSON text.
--
-- Delivery is at least once, so the same event can be written more than once. ReplacingMergeTree keeps one row per
-- event_id (the last one written), but only when it merges parts, and it merges when it wants: every query reads this
-- table with FINAL, which gives the same answer before and after a merge.
--
-- Rows of the same event are in the same partition (the month of the instant the event carries), which is what lets
-- ClickHouse drop the repeats. aggregate_id is empty for the events whose aggregate is a donor.
CREATE TABLE IF NOT EXISTS events
(
    event_id          UUID,
    event_type        LowCardinality(String),
    producer          LowCardinality(String),
    aggregate_id      String,
    aggregate_version UInt64,
    occurred_at       DateTime64(3, 'UTC'),
    schema_version    UInt32,
    correlation_id    String,
    known             Bool,
    payload           String,
    stored_at         DateTime64(3, 'UTC')
)
ENGINE = ReplacingMergeTree(stored_at)
PARTITION BY toYYYYMM(occurred_at)
ORDER BY event_id;
