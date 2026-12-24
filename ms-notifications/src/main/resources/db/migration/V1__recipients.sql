-- The donors as this service knows them, from the events of ms-donors (YAW-387). No name, no address: the contact lives
-- in its own table.
CREATE TABLE recipient (
    donor_id            UUID PRIMARY KEY,
    user_id             TEXT UNIQUE,             -- Keycloak sub; joins a token to the donor
    communications      BOOLEAN     NOT NULL,    -- consent COMMUNICATIONS; false while it is not known
    consent_version     BIGINT      NOT NULL,    -- version of the donor each group of values comes from; -1: none yet
    eligible            BOOLEAN,                 -- null while it is not known
    eligibility_version BIGINT      NOT NULL,
    -- The account was deleted. The row stays with nothing but its id, so that a late event does not bring the donor back.
    erased              BOOLEAN     NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_recipient_erased CHECK (NOT erased OR (user_id IS NULL AND NOT communications AND eligible IS NULL))
);
