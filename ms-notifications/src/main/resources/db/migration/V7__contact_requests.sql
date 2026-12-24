-- Who asked a donor to contact the blood bank, and when (YAW-397). Never why. The donor is only the pseudonymous id, so
-- the row outlives the account.
CREATE TABLE contact_request (
    id              UUID PRIMARY KEY,
    donor_id        UUID        NOT NULL,
    requested_by    TEXT        NOT NULL,        -- sub of the administrator
    idempotency_key TEXT        NOT NULL,
    requested_at    TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_contact_request_key UNIQUE (requested_by, idempotency_key)
);
CREATE INDEX ix_contact_request_donor ON contact_request (donor_id, requested_at DESC, id);
