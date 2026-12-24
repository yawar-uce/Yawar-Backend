-- ms-traceability: the append-only ledger of the domain events (YAW-DOC-07 §7.3.9, YAW-380).
-- outbox and inbox come from yawar-platform (V0_1).

CREATE TABLE event_ledger (
    position          BIGINT PRIMARY KEY CHECK (position > 0),
    -- The inbox forgets after 30 days; the ledger never holds an event twice.
    event_id          UUID        NOT NULL,
    event_type        TEXT        NOT NULL,
    aggregate_id      TEXT        NOT NULL,
    aggregate_version BIGINT      NOT NULL,
    occurred_at       TIMESTAMPTZ NOT NULL,
    recorded_at       TIMESTAMPTZ NOT NULL,
    producer          TEXT        NOT NULL,
    correlation_id    TEXT        NOT NULL,
    -- Text and not jsonb: these are the very bytes that were hashed (docs/asyncapi/ms-traceability.yaml).
    payload           TEXT        NOT NULL CHECK (payload IS JSON),
    previous_hash     CHAR(64)    NOT NULL,
    hash              CHAR(64)    NOT NULL
);

-- The last row, or position 0 and 64 zeros. Every writer locks it first, so the rows are numbered without gaps and
-- chained one after the other whatever the number of replicas; it also shows that the end of the ledger was cut off.
CREATE TABLE ledger_head (
    only_one BOOLEAN  PRIMARY KEY DEFAULT true CHECK (only_one),
    position BIGINT   NOT NULL,
    hash     CHAR(64) NOT NULL
);
INSERT INTO ledger_head (position, hash) VALUES (0, repeat('0', 64));
