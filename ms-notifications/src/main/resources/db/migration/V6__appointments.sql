-- Appointments whose donor may need a reminder (YAW-391). Projection of the events of ms-appointments.
CREATE TABLE appointment (
    id            UUID PRIMARY KEY,
    donor_id      UUID        NOT NULL,
    version       BIGINT      NOT NULL,
    visit_date    DATE,                          -- null: cancelled or already donated
    starts_at     TIMESTAMPTZ,
    point_name    TEXT,
    point_address TEXT,
    remind_at     TIMESTAMPTZ,                   -- null: nothing to remind
    forget_after  TIMESTAMPTZ NOT NULL           -- its beginning, or its last change when there is no visit
);
CREATE INDEX ix_appointment_due ON appointment (remind_at) WHERE remind_at IS NOT NULL;
CREATE INDEX ix_appointment_donor ON appointment (donor_id);
CREATE INDEX ix_appointment_forget ON appointment (forget_after);

-- A message about a visit is of no use once it began.
ALTER TABLE delivery ADD COLUMN expires_at TIMESTAMPTZ;
