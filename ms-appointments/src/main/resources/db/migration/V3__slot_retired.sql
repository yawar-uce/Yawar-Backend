-- ms-appointments: retired slots (ADR-048, YAW-239). A point edit keeps the slots that already have bookings even
-- when the new schedule no longer produces them, so their appointments are honoured. Such a slot is retired: it is
-- not offered and takes no new place (booking or reschedule into it), but its appointments can still be cancelled
-- or moved out of it.
ALTER TABLE slot ADD COLUMN retired BOOLEAN NOT NULL DEFAULT false;
