-- A fridge of a demonstration (YAW-296, ADR-051): its sensor is the simulator, run on purpose against qa or production.
-- The flag is set when the fridge is registered and travels in the three excursion events, so the quarantine an
-- excursion causes and the audit trail can tell it from a real one. Every fridge that exists is real.
ALTER TABLE fridge ADD COLUMN demo BOOLEAN NOT NULL DEFAULT false;
