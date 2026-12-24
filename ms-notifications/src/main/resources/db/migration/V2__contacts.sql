-- How to reach each donor (YAW-388). The address and the chat are personal data: AES-GCM with the key
-- NOTIFICATIONS_CONTACT_KEY, stored as "key id length | key id | IV | ciphertext and tag". The row goes away with the account.
CREATE TABLE contact (
    donor_id  UUID PRIMARY KEY,
    channel   TEXT        NOT NULL CONSTRAINT ck_contact_channel CHECK (channel IN ('EMAIL', 'TELEGRAM', 'PUSH')),
    email     BYTEA,
    chat_id   BYTEA,
    linked_at TIMESTAMPTZ,
    version   BIGINT      NOT NULL,              -- If-Match of the settings
    CONSTRAINT ck_contact_telegram CHECK ((chat_id IS NULL) = (linked_at IS NULL)),
    CONSTRAINT ck_contact_channel_chat CHECK (channel <> 'TELEGRAM' OR chat_id IS NOT NULL)
);
