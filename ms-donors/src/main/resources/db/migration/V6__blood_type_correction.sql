-- A donor asks staff to review a confirmed blood type (HU-04 scenario 2). No free text: it would collect health data.
CREATE TABLE blood_type_correction (
    id           UUID PRIMARY KEY,
    donor_id     UUID        NOT NULL REFERENCES donor (id) ON DELETE RESTRICT,
    requested_at TIMESTAMPTZ NOT NULL,
    resolved_at  TIMESTAMPTZ,
    resolved_by  UUID                                    -- Keycloak subject of the staff member
);

-- One open request per donor, also when two arrive at the same time.
CREATE UNIQUE INDEX uq_blood_type_correction_open ON blood_type_correction (donor_id) WHERE resolved_at IS NULL;
