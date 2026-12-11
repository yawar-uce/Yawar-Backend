-- Continuous aggregate for charts and reports (ADR-049): min, max and average per sensor in 5-minute buckets.
-- WITH NO DATA is what allows creating it inside Flyway's transaction; the policy fills it in the background.
CREATE MATERIALIZED VIEW reading_5min WITH (timescaledb.continuous) AS
SELECT sensor_id,
       time_bucket(INTERVAL '5 minutes', ts) AS bucket,
       min(temperature)                      AS min_temperature,
       max(temperature)                      AS max_temperature,
       avg(temperature)                      AS avg_temperature
FROM reading
GROUP BY sensor_id, time_bucket(INTERVAL '5 minutes', ts)
WITH NO DATA;

-- Refreshes the last hour every 5 minutes, leaving the open bucket out. Older buckets are final: the compression
-- policy of reading (7 days) never touches the aggregate.
SELECT add_continuous_aggregate_policy('reading_5min',
    start_offset      => INTERVAL '1 hour',
    end_offset        => INTERVAL '5 minutes',
    schedule_interval => INTERVAL '5 minutes');
