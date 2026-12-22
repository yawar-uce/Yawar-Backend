-- ms-distribution: blood requests of the hospitals and the state of their saga (YAW-DOC-07 §7.3.4).
-- outbox and inbox come from yawar-platform (V0_1).

CREATE TABLE distribution_request (
    id              UUID PRIMARY KEY,
    -- Claim "site" of the users of the hospital, exactly as it came. Text: it is not an id of another service.
    hospital_code   VARCHAR(64) NOT NULL CHECK (hospital_code ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    idempotency_key VARCHAR(64) NOT NULL,
    blood_type      VARCHAR(10) NOT NULL
        CHECK (blood_type IN ('O_NEG', 'O_POS', 'A_NEG', 'A_POS', 'B_NEG', 'B_POS', 'AB_NEG', 'AB_POS')),
    component       VARCHAR(20) NOT NULL CHECK (component IN ('WHOLE_BLOOD', 'RBC', 'PLASMA', 'PLATELETS')),
    quantity        INT         NOT NULL CHECK (quantity BETWEEN 1 AND 50),
    priority        VARCHAR(10) NOT NULL CHECK (priority IN ('ROUTINE', 'URGENT', 'EMERGENCY')),
    status          VARCHAR(20) NOT NULL
        CHECK (status IN ('PENDING', 'RESERVED', 'DISPATCHED', 'DELIVERED', 'REJECTED', 'CANCELLED', 'FAILED')),
    status_reason   VARCHAR(40),
    -- Saga: the step ms-inventory has not answered, who asked for it and the outbox row of its command. The timeout
    -- counts from outbox.published_at of that row, so it starts when the command leaves, not when it is written.
    pending_step    VARCHAR(10) CHECK (pending_step IN ('RESERVE', 'DISPATCH', 'DELIVER')),
    step_message_id UUID,
    step_actor      VARCHAR(64),
    attempts        INT         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    reservation_id  UUID,
    reserved_until  TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_request_idempotency UNIQUE (hospital_code, idempotency_key),
    CONSTRAINT ck_request_step CHECK ((pending_step IS NULL) = (step_message_id IS NULL))
);

-- The answers of ms-inventory name the reservation.
CREATE UNIQUE INDEX uq_request_reservation ON distribution_request (reservation_id) WHERE reservation_id IS NOT NULL;
-- Priority dispatcher: the oldest request of each priority that waits its turn.
CREATE INDEX ix_request_waiting ON distribution_request (priority, created_at, id)
    WHERE status = 'PENDING' AND pending_step IS NULL;
-- Reservations in flight and the timeout sweep.
CREATE INDEX ix_request_step ON distribution_request (pending_step) WHERE pending_step IS NOT NULL;
-- The list of a hospital, newest first.
CREATE INDEX ix_request_hospital ON distribution_request (hospital_code, created_at DESC, id);

CREATE TABLE request_unit (
    request_id UUID        NOT NULL REFERENCES distribution_request (id) ON DELETE CASCADE,
    unit_id    UUID        NOT NULL,
    bank_id    UUID        NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (request_id, unit_id)
);

-- One row per change of status, written in the transaction of the change and never updated.
CREATE TABLE request_status_history (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    request_id  UUID        NOT NULL REFERENCES distribution_request (id) ON DELETE CASCADE,
    from_status VARCHAR(20),
    to_status   VARCHAR(20) NOT NULL,
    reason      VARCHAR(40),
    actor       VARCHAR(64) NOT NULL,
    changed_at  TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_request_history ON request_status_history (request_id, id);
