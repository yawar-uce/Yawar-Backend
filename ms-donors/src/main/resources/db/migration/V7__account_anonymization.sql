-- Deletion of an account by anonymization (HU-05, LOPDP, ADR-047, YAW-41). The donor row stays, so the donation history
-- keeps its donor id; user_id becomes a random UUID and the data of the person is removed.
ALTER TABLE donor
    ADD COLUMN anonymized_at TIMESTAMPTZ,
    -- The database refuses any later write that would put personal or health data back.
    ADD CONSTRAINT ck_donor_anonymized_is_empty CHECK (anonymized_at IS NULL OR
        num_nonnulls(blood_type, blood_type_key_id, blood_type_confirmed_at, birth_date, sex, weight,
                     preferred_point_id, phone, telegram_username, preferred_channel) = 0);

-- Sign-ins made before the deletion must not create a profile again. Only a SHA-256 of the account's subject and the
-- time. It holds no donor id, but it is not unlinkable: the time matches donor.anonymized_at and consent.revoked_at, so
-- whoever knows the old subject and reads this database can find the anonymized donor (known limit, ADR-047).
CREATE TABLE deleted_account (
    sub_hash   BYTEA PRIMARY KEY,
    deleted_at TIMESTAMPTZ NOT NULL
);
