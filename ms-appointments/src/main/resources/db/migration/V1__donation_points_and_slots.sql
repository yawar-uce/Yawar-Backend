-- ms-appointments: donation points, weekly schedules and slots (ADR-048, YAW-238). outbox and inbox come from
-- yawar-platform (V0_1). appointment, donation and eligibility belong to later tasks.

CREATE TABLE donation_point (
    id         UUID PRIMARY KEY,
    type       TEXT             NOT NULL,
    name       TEXT             NOT NULL,
    address    TEXT             NOT NULL,
    lat        DOUBLE PRECISION NOT NULL,
    lon        DOUBLE PRECISION NOT NULL,
    valid_from DATE,                                   -- local date in America/Guayaquil, inclusive
    valid_to   DATE,
    status     TEXT             NOT NULL DEFAULT 'ACTIVE',
    version    BIGINT           NOT NULL DEFAULT 0,    -- optimistic locking: ETag / If-Match -> 412
    created_at TIMESTAMPTZ      NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ      NOT NULL DEFAULT now(),
    CONSTRAINT ck_point_type CHECK (type IN ('FIXED', 'TEMPORARY')),
    CONSTRAINT ck_point_status CHECK (status IN ('ACTIVE', 'CLOSED')),
    CONSTRAINT ck_point_lat CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT ck_point_lon CHECK (lon BETWEEN -180 AND 180),
    -- A drive has a validity window, a fixed point has none.
    CONSTRAINT ck_point_window CHECK (
        (type = 'FIXED' AND valid_from IS NULL AND valid_to IS NULL)
        OR (type = 'TEMPORARY' AND valid_from IS NOT NULL AND valid_to IS NOT NULL AND valid_to >= valid_from))
);

CREATE INDEX idx_donation_point_status ON donation_point (status);

CREATE TABLE point_schedule (
    point_id     UUID     NOT NULL REFERENCES donation_point (id) ON DELETE CASCADE,
    day_of_week  SMALLINT NOT NULL,                    -- ISO: 1 = Monday ... 7 = Sunday
    opens        TIME     NOT NULL,                    -- local time in America/Guayaquil
    closes       TIME     NOT NULL,
    slot_minutes INTEGER  NOT NULL,
    capacity     INTEGER  NOT NULL,
    PRIMARY KEY (point_id, day_of_week, opens),
    CONSTRAINT ck_schedule_day CHECK (day_of_week BETWEEN 1 AND 7),
    CONSTRAINT ck_schedule_window CHECK (opens < closes),
    CONSTRAINT ck_schedule_slot CHECK (slot_minutes > 0),
    CONSTRAINT ck_schedule_capacity CHECK (capacity > 0)
);

CREATE TABLE slot (
    id        UUID PRIMARY KEY,
    point_id  UUID        NOT NULL REFERENCES donation_point (id),   -- RESTRICT: slots hold bookings
    starts_at TIMESTAMPTZ NOT NULL,
    capacity  INTEGER     NOT NULL,
    booked    INTEGER     NOT NULL DEFAULT 0,
    version   BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT ck_slot_capacity CHECK (capacity > 0),
    CONSTRAINT ck_slot_booked CHECK (booked >= 0 AND booked <= capacity),
    -- Makes slot generation idempotent: INSERT ... ON CONFLICT DO NOTHING.
    -- Also serves free-slot lookups by point and date range.
    CONSTRAINT uq_slot_point_start UNIQUE (point_id, starts_at)
);
