-- Fridge registration (YAW-242, HU-13): a label people recognise (it travels in the alert), the creation time and the
-- Idempotency-Key of the POST that registered it, so a retried request finds the stored fridge instead of a twin.
ALTER TABLE fridge
    ADD COLUMN label           TEXT,
    ADD COLUMN created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN idempotency_key TEXT;

UPDATE fridge SET label = id::text WHERE label IS NULL;

ALTER TABLE fridge
    ALTER COLUMN label SET NOT NULL,
    ADD CONSTRAINT ck_fridge_label CHECK (char_length(label) BETWEEN 1 AND 80),
    ADD CONSTRAINT ck_fridge_key CHECK (idempotency_key IS NULL OR char_length(idempotency_key) BETWEEN 8 AND 64);

-- The database arbitrates both: one fridge per key, and one label per location (case-insensitive).
CREATE UNIQUE INDEX ux_fridge_idempotency_key ON fridge (idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE UNIQUE INDEX ux_fridge_label_per_location ON fridge (location_id, lower(label));
