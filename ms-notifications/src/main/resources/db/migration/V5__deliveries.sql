-- Messages that also go out by email or Telegram (YAW-390). No address and no text here: they are read when it is sent.
CREATE TABLE delivery (
    id              UUID PRIMARY KEY,
    source          TEXT        NOT NULL,        -- the one of the message: event id, or the key of what caused it
    notification_id UUID        NOT NULL,        -- no foreign key: the log outlives the inbox of a deleted account
    donor_id        UUID,                        -- null after the account was deleted
    kind            TEXT        NOT NULL,
    channel         TEXT        NOT NULL,
    status          TEXT        NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'CANCELLED')),
    attempts        INTEGER     NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ,                 -- only while PENDING
    error_code      TEXT,
    created_at      TIMESTAMPTZ NOT NULL,
    sent_at         TIMESTAMPTZ,
    CONSTRAINT uq_delivery UNIQUE (source, donor_id, channel),
    CONSTRAINT ck_delivery_next CHECK ((status = 'PENDING') = (next_attempt_at IS NOT NULL))
);
CREATE INDEX ix_delivery_pending ON delivery (channel, next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ix_delivery_created ON delivery (created_at DESC, id);
CREATE INDEX ix_delivery_donor ON delivery (donor_id);
