-- The history of a unit also says why a unit went back to QUARANTINE (COLD_CHAIN_EXCURSION or MANUAL, with the
-- optional note of the staff member) and which cold-chain excursion caused a quarantine or a discard. The id of the
-- excursion belongs to ms-cold-chain: it is only kept, there is no foreign key (database per service).
ALTER TABLE unit_status_history ADD COLUMN excursion_id UUID;

ALTER TABLE unit_status_history DROP CONSTRAINT ck_unit_status_history_reason;
ALTER TABLE unit_status_history DROP CONSTRAINT ck_unit_status_history_note;

-- A discard always has a reason; a quarantine may have one (the creation of a unit, and the entries written before
-- this migration, have none); no other change has a reason. A note or an excursion needs a reason.
ALTER TABLE unit_status_history ADD CONSTRAINT ck_unit_status_history_reason CHECK (
    (to_status = 'DISCARDED' AND reason IS NOT NULL
        AND reason IN ('EXPIRED', 'COLD_CHAIN_BREACH', 'DAMAGED', 'CONTAMINATED', 'FAILED_SCREENING', 'OTHER'))
    OR (to_status = 'QUARANTINE' AND (reason IS NULL OR reason IN ('COLD_CHAIN_EXCURSION', 'MANUAL')))
    OR (to_status NOT IN ('DISCARDED', 'QUARANTINE') AND reason IS NULL));
ALTER TABLE unit_status_history ADD CONSTRAINT ck_unit_status_history_note
    CHECK (reason IS NOT NULL OR (note IS NULL AND excursion_id IS NULL));
