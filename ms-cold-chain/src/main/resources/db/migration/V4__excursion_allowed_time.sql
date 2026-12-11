-- The excursion that exceeded the allowed time (RF-30, HU-15), as opposed to one that only left the range (RF-29, the
-- alert). The moment, on sensor time, is also the guard that makes the transition happen exactly once.
ALTER TABLE excursion ADD COLUMN exceeded_at TIMESTAMPTZ;
ALTER TABLE excursion ADD CONSTRAINT ck_excursion_exceeded CHECK (exceeded_at IS NULL OR exceeded_at >= started_at);
