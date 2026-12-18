-- Audit of the changes to the donor profile (RNF-03, RF-10): who, when and the previous value, one row per field.
-- The previous values are personal and health data: encrypted like the blood type, removed by anonymization (YAW-41).
CREATE TABLE profile_audit (
    id             UUID PRIMARY KEY,
    donor_id       UUID        NOT NULL REFERENCES donor (id) ON DELETE RESTRICT,
    actor_user_id  UUID        NOT NULL,               -- Keycloak subject of who made the change
    field          TEXT        NOT NULL,
    previous_value BYTEA,                              -- AES-GCM ciphertext; null when the field was empty
    key_id         TEXT,
    changed_at     TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_profile_audit_donor ON profile_audit (donor_id, changed_at);
