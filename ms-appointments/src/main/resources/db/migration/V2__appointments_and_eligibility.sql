-- ms-appointments: appointments and the eligibility projection (ADR-048, YAW-239). The donation table belongs to
-- YAW-240.

CREATE TABLE appointment (
    id              UUID PRIMARY KEY,
    donor_id        UUID        NOT NULL,                 -- pseudonymous id from ms-donors, no foreign key (other service)
    -- SET NULL, not RESTRICT: a free future slot that only CANCELLED appointments point at must stay deletable
    -- (point edit/close regenerates slots), and the appointment keeps point_id and starts_at as its own record.
    -- A BOOKED appointment can never lose its slot: ck_appointment_booked_slot makes that delete fail, as a
    -- safety net on top of the booked = 0 guard of the delete.
    slot_id         UUID REFERENCES slot (id) ON DELETE SET NULL,
    point_id        UUID        NOT NULL REFERENCES donation_point (id),
    starts_at       TIMESTAMPTZ NOT NULL,
    date            DATE        NOT NULL,                 -- local date in America/Guayaquil (RN-02 counts days there)
    status          TEXT        NOT NULL DEFAULT 'BOOKED',
    cancel_reason   TEXT,
    idempotency_key TEXT        NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,       -- If-Match -> 412
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_appointment_status CHECK (status IN ('BOOKED', 'CANCELLED', 'COMPLETED', 'NO_SHOW')),
    CONSTRAINT ck_appointment_reason CHECK (
        (status = 'CANCELLED' AND cancel_reason IN ('DONOR', 'POINT_CLOSED'))
        OR (status <> 'CANCELLED' AND cancel_reason IS NULL)),
    CONSTRAINT ck_appointment_booked_slot CHECK (status <> 'BOOKED' OR slot_id IS NOT NULL),
    CONSTRAINT ck_appointment_key CHECK (char_length(idempotency_key) BETWEEN 1 AND 128),
    -- Retrying a POST with the same Idempotency-Key finds the stored appointment.
    CONSTRAINT uq_appointment_idempotency UNIQUE (donor_id, idempotency_key)
);

-- RN-02: at most one appointment per donor and day that is not cancelled ...
CREATE UNIQUE INDEX uq_appointment_donor_day ON appointment (donor_id, date) WHERE status <> 'CANCELLED';
-- ... and at most one active (BOOKED) appointment per donor.
CREATE UNIQUE INDEX uq_appointment_donor_booked ON appointment (donor_id) WHERE status = 'BOOKED';

-- Slot -> appointments lookups (and the FK action when a slot row is deleted).
CREATE INDEX idx_appointment_slot ON appointment (slot_id);
-- Appointments of a point to cancel when it closes (RN-04) and staff lists by point and day.
CREATE INDEX idx_appointment_point_booked ON appointment (point_id, starts_at) WHERE status = 'BOOKED';

CREATE TABLE eligibility (
    donor_id          UUID PRIMARY KEY,
    -- Keycloak sub, the link from a token to a donor. NULL only after the subject moved to another donor (the
    -- consumer clears the old row in the same transaction before it writes the new one).
    user_id           TEXT UNIQUE,
    eligible          BOOLEAN NOT NULL,
    next_date         DATE,                               -- first local date the donor can book for
    profile_complete  BOOLEAN NOT NULL,
    aggregate_version BIGINT  NOT NULL,                   -- an event with an older or equal version is ignored
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
