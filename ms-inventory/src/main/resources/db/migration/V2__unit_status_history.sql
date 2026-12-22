-- The history of a blood unit: one row per change of state, written in the transaction that stores the unit.
-- Rows are only ever inserted. "actor" is the user id of the staff member (sub of the token) or 'system'; it is an
-- identifier, never a name. The reason and the note are those of a discard.
CREATE TABLE unit_status_history (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    unit_id     UUID         NOT NULL REFERENCES blood_unit (id),
    from_status VARCHAR(20)
        CHECK (from_status IN ('QUARANTINE', 'AVAILABLE', 'RESERVED', 'IN_TRANSIT', 'DELIVERED', 'DISCARDED')),
    to_status   VARCHAR(20)  NOT NULL
        CHECK (to_status IN ('QUARANTINE', 'AVAILABLE', 'RESERVED', 'IN_TRANSIT', 'DELIVERED', 'DISCARDED')),
    reason      VARCHAR(30),
    note        VARCHAR(200),
    actor       VARCHAR(255) NOT NULL,
    changed_at  TIMESTAMPTZ  NOT NULL,
    -- Only a discard has a reason and a note, and it always has a reason (as in blood_unit).
    CONSTRAINT ck_unit_status_history_reason CHECK ((to_status = 'DISCARDED') = (reason IS NOT NULL)),
    CONSTRAINT ck_unit_status_history_note CHECK (note IS NULL OR to_status = 'DISCARDED')
);

-- GET /units/{id}/history: the changes of one unit, oldest first (the id breaks ties of the same instant).
CREATE INDEX ix_unit_status_history_unit ON unit_status_history (unit_id, changed_at, id);

-- Units that exist already start their history with their current state: the date and the reason of a discard made
-- before this migration are kept (updated_at is the instant of the last change of the unit).
INSERT INTO unit_status_history (unit_id, from_status, to_status, reason, note, actor, changed_at)
SELECT id, NULL, status, discard_reason, discard_note, 'migration', updated_at
FROM blood_unit
ORDER BY updated_at, id;
