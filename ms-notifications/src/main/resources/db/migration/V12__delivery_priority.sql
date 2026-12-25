-- Invitations of campaigns go out after every other message (YAW-410): they share the limit of Telegram with the
-- messages of the appointments, and thousands of them are queued at once.
ALTER TABLE delivery ADD COLUMN priority SMALLINT NOT NULL DEFAULT 0;    -- 0 goes first; 1 the invitations of campaigns
DROP INDEX ix_delivery_pending;
CREATE INDEX ix_delivery_pending ON delivery (channel, priority, next_attempt_at, id) WHERE status = 'PENDING';
