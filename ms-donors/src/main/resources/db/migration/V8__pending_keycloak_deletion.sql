-- Accounts already anonymized whose Keycloak user is still to be deleted (ADR-047, YAW-41). Written in the transaction
-- of the anonymization and removed as soon as Keycloak confirms: the only place that keeps the subject, and only until
-- then. donor_id (null if the account had no profile) is where a failure is audited.
CREATE TABLE pending_keycloak_deletion (
    user_id         UUID PRIMARY KEY,
    donor_id        UUID REFERENCES donor (id) ON DELETE RESTRICT,
    requested_at    TIMESTAMPTZ NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    attempts        INTEGER     NOT NULL DEFAULT 0
);

CREATE INDEX ix_pending_keycloak_deletion_due ON pending_keycloak_deletion (next_attempt_at);
