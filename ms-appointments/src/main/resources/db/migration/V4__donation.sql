-- ms-appointments: the record of each donation, written at intake (ADR-048, YAW-240).
--
-- One row per COMPLETED appointment. It holds identifiers only plus recorded_by, the Keycloak subject of the staff
-- member who recorded it: that column stays in this database (audit) and never reaches an event, a response or a log.
-- No clinical data (blood type, volume, results) is stored here: that belongs to other bounded contexts.
--
-- Foreign keys are consistent with what closing a point does: a closed point keeps its slot rows that still have
-- places taken (only free future slots are deleted, ADR-048), and the appointment keeps point_id and starts_at as its
-- own record, so neither the appointment nor the point a donation names can disappear. appointment.slot_id may be
-- NULL only for CANCELLED appointments, which never have a donation; the donation does not reference the slot.

CREATE TABLE donation (
    id              UUID PRIMARY KEY,
    appointment_id  UUID        NOT NULL UNIQUE REFERENCES appointment (id),     -- one donation per appointment
    donor_id        UUID        NOT NULL,                  -- pseudonymous id from ms-donors, no foreign key
    point_id        UUID        NOT NULL REFERENCES donation_point (id),
    donated_at      TIMESTAMPTZ NOT NULL,                  -- the database clock (now()) of the recording transaction
    date            DATE        NOT NULL,                  -- local date (America/Guayaquil) of donated_at
    recorded_by     TEXT        NOT NULL,                  -- staff subject; audit only, never in events or logs
    idempotency_key TEXT        NOT NULL UNIQUE,           -- a retried POST finds the stored donation
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_donation_key CHECK (char_length(idempotency_key) BETWEEN 8 AND 64)
);

-- Local safety net of the minimum interval between donations (latest donation of a donor).
CREATE INDEX idx_donation_donor_date ON donation (donor_id, date);
