-- One-time codes to stop the invitations of campaigns without signing in (YAW-410): each invitation that goes out carries
-- one. Only the SHA-256 of the code is stored. A code works once and for 90 days, and goes away with the account.
CREATE TABLE campaign_stop_code (
    code_hash  TEXT PRIMARY KEY,
    donor_id   UUID        NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ
);
CREATE INDEX ix_campaign_stop_code_donor ON campaign_stop_code (donor_id);
CREATE INDEX ix_campaign_stop_code_expires ON campaign_stop_code (expires_at);
