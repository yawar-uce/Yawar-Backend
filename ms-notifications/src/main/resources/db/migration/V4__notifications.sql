-- Messages of the app (YAW-389). One row for each message, also when several people read it.
CREATE TABLE notification (
    id         UUID PRIMARY KEY,
    source     TEXT        NOT NULL UNIQUE,      -- what caused it: the same cause never writes a second message
    kind       TEXT        NOT NULL,
    audiences  TEXT[]      NOT NULL,             -- donor:<donorId>, hospital:<site>, role:<realm role>
    title      TEXT        NOT NULL,
    body       TEXT        NOT NULL,
    link       TEXT,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_notification_audiences ON notification USING gin (audiences);

CREATE TABLE notification_read (
    notification_id UUID        NOT NULL REFERENCES notification (id) ON DELETE CASCADE,
    user_id         TEXT        NOT NULL,        -- sub of the token
    read_at         TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (notification_id, user_id)
);

-- The stocks a message about a blood bank speaks of, while its window is open.
CREATE TABLE stock_alert (
    notification_id UUID    NOT NULL REFERENCES notification (id) ON DELETE CASCADE,
    blood_type      TEXT    NOT NULL,
    component       TEXT    NOT NULL,
    available       INTEGER NOT NULL,
    minimum         INTEGER NOT NULL,
    PRIMARY KEY (notification_id, blood_type, component)
);
