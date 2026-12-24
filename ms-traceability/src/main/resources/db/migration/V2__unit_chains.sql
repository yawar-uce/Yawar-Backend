-- Projection of the ledger (YAW-381): nothing here is a source of truth. It is written in the transaction of the row of
-- the ledger it comes from, and it can be thrown away and built again from the ledger.

-- What each event is about, to find the events of a chain.
CREATE TABLE event_ref (
    kind     TEXT   NOT NULL,
    ref_id   UUID   NOT NULL,
    position BIGINT NOT NULL,
    PRIMARY KEY (kind, ref_id, position)
);
CREATE INDEX ix_event_ref_position ON event_ref (position);

-- One row per unit, for the searches. The detail is read from the ledger.
CREATE TABLE unit_trace (
    unit_id       UUID PRIMARY KEY,
    donation_id   UUID,
    donor_id      UUID,
    component     TEXT,
    blood_type    TEXT,
    state         TEXT        NOT NULL,
    state_reason  TEXT,
    hospital_code TEXT,
    request_id    UUID,
    missing_links TEXT[]      NOT NULL,
    last_event_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_unit_trace_latest ON unit_trace (last_event_at DESC, unit_id);
CREATE INDEX ix_unit_trace_donation ON unit_trace (donation_id);
CREATE INDEX ix_unit_trace_donor ON unit_trace (donor_id, last_event_at DESC);

-- What each chain is tied to: an event about one of these changes the unit, also when it does not name it.
CREATE TABLE unit_link (
    kind    TEXT NOT NULL,
    ref_id  UUID NOT NULL,
    unit_id UUID NOT NULL,
    PRIMARY KEY (kind, ref_id, unit_id)
);
CREATE INDEX ix_unit_link_unit ON unit_link (unit_id);

-- Version of the code that built the projection: a newer one builds it again when the service starts.
CREATE TABLE projection_state (
    only_one BOOLEAN PRIMARY KEY DEFAULT true CHECK (only_one),
    version  INT NOT NULL
);
INSERT INTO projection_state (version) VALUES (0);
