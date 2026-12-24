-- ms-traceability: the append-only ledger of the domain events (YAW-DOC-07 §7.3.9, YAW-380).
-- outbox and inbox come from yawar-platform (V0_1).

CREATE TABLE event_ledger (
    position          BIGINT PRIMARY KEY CHECK (position > 0),
    -- The inbox forgets after 30 days; the ledger never holds an event twice.
    event_id          UUID        NOT NULL UNIQUE,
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

-- The user of the service owns these tables, so a REVOKE would not stop it: triggers do.
CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'append-only: % on % is not allowed', TG_OP, TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END $$;

CREATE TRIGGER event_ledger_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON event_ledger
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
CREATE TRIGGER ledger_head_append_only BEFORE DELETE OR TRUNCATE ON ledger_head
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();

-- A new row follows the last one, and only that moves the head.
CREATE FUNCTION follow_the_head() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE ledger_head SET position = NEW.position, hash = NEW.hash
        WHERE position = NEW.position - 1 AND hash = NEW.previous_hash;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'append-only: row % does not follow the last one', NEW.position
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER event_ledger_follows_the_head AFTER INSERT ON event_ledger
    FOR EACH ROW EXECUTE FUNCTION follow_the_head();

CREATE FUNCTION head_is_the_last_row() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.position <> OLD.position + 1
        OR NOT EXISTS (SELECT 1 FROM event_ledger WHERE position = NEW.position AND hash = NEW.hash) THEN
        RAISE EXCEPTION 'append-only: the head only moves with a new row' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER ledger_head_moves_forward BEFORE UPDATE ON ledger_head
    FOR EACH ROW EXECUTE FUNCTION head_is_the_last_row();
