-- One-time codes to link a Telegram chat (YAW-388): only the SHA-256 of the code. They are kept for the limit per hour.
CREATE TABLE telegram_link (
    code_hash  TEXT PRIMARY KEY,
    donor_id   UUID        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    closed_at  TIMESTAMPTZ                       -- used, replaced or cancelled
);
CREATE INDEX ix_telegram_link_donor ON telegram_link (donor_id, created_at);

-- The next message of the bot to read: Telegram gives the older ones again until it is told.
CREATE TABLE telegram_offset (
    only_row    BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (only_row),
    next_update BIGINT NOT NULL
);
INSERT INTO telegram_offset (next_update) VALUES (0);
