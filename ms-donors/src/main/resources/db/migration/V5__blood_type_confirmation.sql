-- Staff confirm the declared blood type (RN-10); from then on only recruitment changes it (RF-10, YAW-40).
-- blood_type_confirmed_at means "confirmed since": a later correction keeps it; profile_audit dates each change.
ALTER TABLE donor
    ADD COLUMN blood_type_confirmed_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_donor_confirmed_has_type CHECK (blood_type_confirmed_at IS NULL OR blood_type IS NOT NULL);
