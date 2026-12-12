-- ms-appointments: the staff list of a point and day, and the NO_SHOW job (ADR-048, YAW-240).

-- The intake list: GET /appointments?pointId&date reads every non-cancelled appointment of one point and local date.
-- The existing idx_appointment_point_booked covers only BOOKED rows by start time, so it cannot answer this.
CREATE INDEX idx_appointment_point_date ON appointment (point_id, date);

-- The NO_SHOW job looks for BOOKED appointments of a past local date; BOOKED rows are few, so the index is tiny.
CREATE INDEX idx_appointment_booked_date ON appointment (date) WHERE status = 'BOOKED';
