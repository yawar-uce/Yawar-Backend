-- Restricted retention of the contact of a deleted account (YAW-397, ADR-056). OFF by default: then this table is empty.
-- Encrypted with a key of its own (NOTIFICATIONS_LOOKBACK_KEY). Only the contact requests read it.
CREATE TABLE retained_contact (
    donor_id   UUID PRIMARY KEY,
    email      BYTEA,
    chat_id    BYTEA,
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_retained_contact CHECK (email IS NOT NULL OR chat_id IS NOT NULL)
);
CREATE INDEX ix_retained_contact_expires ON retained_contact (expires_at);

-- Who used one, for what request and when. It stays when the contact is deleted: it has only ids.
CREATE TABLE retained_contact_use (
    request_id UUID PRIMARY KEY REFERENCES contact_request (id),
    donor_id   UUID        NOT NULL,
    used_by    TEXT        NOT NULL,
    used_at    TIMESTAMPTZ NOT NULL
);
