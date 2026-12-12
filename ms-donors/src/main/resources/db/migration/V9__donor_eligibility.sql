-- Eligibility of the donor (RN-01, RF-11, YAW-43, ADR-052). The row holds the last computed state and is the only
-- source of donors.eligibility.changed: the event is a snapshot of these columns, taken in the transaction that
-- changed them. Time-based eligibility only; there are no clinical criteria.
ALTER TABLE donor
    ADD COLUMN eligible                  BOOLEAN     NOT NULL DEFAULT true,
    -- First local date (America/Guayaquil) the donor may donate again; set only while eligible is false.
    ADD COLUMN next_eligible_date        DATE,
    -- NULL until the first snapshot reached the outbox (donors created before this migration, or inserted directly).
    ADD COLUMN eligibility_published_at  TIMESTAMPTZ,
    ADD CONSTRAINT ck_donor_deferral_has_no_eligibility CHECK (next_eligible_date IS NULL OR NOT eligible);

-- An anonymized donor is nobody and cannot donate (ADR-047).
UPDATE donor SET eligible = false WHERE anonymized_at IS NOT NULL;

-- The release job (deferral that ends) and the backfill (snapshot never published) read only their own rows.
CREATE INDEX ix_donor_deferred ON donor (next_eligible_date)
    WHERE eligible = false AND anonymized_at IS NULL;
CREATE INDEX ix_donor_eligibility_unpublished ON donor (id)
    WHERE eligibility_published_at IS NULL AND anonymized_at IS NULL;

-- The projection of DonationRecorded keeps the latest donation date (GREATEST), which commutes, so the version of
-- the aggregate that produced it is not needed. The table is empty: nothing fed it before YAW-43.
ALTER TABLE last_donation
    ADD COLUMN donation_id UUID,
    DROP COLUMN aggregate_version;
