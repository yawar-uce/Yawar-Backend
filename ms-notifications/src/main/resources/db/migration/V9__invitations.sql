-- Invitations of the campaigns of ms-campaigns (YAW-410). Neither the donor nor the campaign is here: the delivery knows
-- the donor while it is pending, and only ms-campaigns knows which campaign an invitation belongs to.
CREATE TABLE invitation (
    invitation_id  UUID PRIMARY KEY,             -- of ms-campaigns: the answer repeats it, and it is handled once
    command_id     UUID        NOT NULL,         -- eventId of the command, the cause of the answer
    correlation_id TEXT        NOT NULL,         -- the conversation of the command, which the answer goes on
    outcome        TEXT        CONSTRAINT ck_invitation_outcome
                               CHECK (outcome IN ('SENT', 'FAILED', 'SKIPPED_CONSENT', 'SKIPPED_OPT_OUT')),
    received_at    TIMESTAMPTZ NOT NULL,
    ended_at       TIMESTAMPTZ,
    CONSTRAINT ck_invitation_end CHECK ((outcome IS NULL) = (ended_at IS NULL))
);
CREATE INDEX ix_invitation_ended ON invitation (ended_at) WHERE ended_at IS NOT NULL;
