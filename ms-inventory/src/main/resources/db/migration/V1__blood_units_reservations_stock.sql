-- ms-inventory (YAW-DOC-07 §7.3.3): blood units, reservations of the dispatch saga, stock thresholds and alerts.
-- The outbox and inbox tables come from yawar-platform (V0_1). Ids of other services (donation, donor, bank, fridge,
-- request) are foreign data: plain UUID columns without a foreign key (database per service, RD-01).

-- One row per ReserveUnits command; the primary key (chosen by ms-distribution) deduplicates the saga commands.
-- A tombstone (a release that arrived before its reserve) has no type, component or request.
CREATE TABLE reservation (
    id               UUID        PRIMARY KEY,
    request_id       UUID,
    bank_id          UUID,
    blood_type       VARCHAR(10),
    component        VARCHAR(20),
    quantity         INT         NOT NULL CHECK (quantity >= 0),
    status           VARCHAR(20) NOT NULL
        CHECK (status IN ('CONFIRMED', 'REJECTED', 'RELEASED', 'DISPATCHED', 'DELIVERED')),
    rejection_reason VARCHAR(40),
    expires_at       TIMESTAMPTZ,
    version          BIGINT      NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_reservation_confirmed_has_ttl CHECK (status <> 'CONFIRMED' OR expires_at IS NOT NULL)
);

-- The time-to-live sweep: confirmed reservations by expiry (partial index, stays small).
CREATE INDEX ix_reservation_ttl ON reservation (expires_at) WHERE status = 'CONFIRMED';

CREATE TABLE blood_unit (
    id             UUID        PRIMARY KEY,
    donation_id    UUID        NOT NULL,
    donor_id       UUID        NOT NULL,
    blood_type     VARCHAR(10)
        CHECK (blood_type IN ('O_NEG', 'O_POS', 'A_NEG', 'A_POS', 'B_NEG', 'B_POS', 'AB_NEG', 'AB_POS')),
    component      VARCHAR(20) NOT NULL CHECK (component IN ('WHOLE_BLOOD', 'RBC', 'PLASMA', 'PLATELETS')),
    collected_at   TIMESTAMPTZ NOT NULL,
    expires_at     TIMESTAMPTZ NOT NULL,
    status         VARCHAR(20) NOT NULL
        CHECK (status IN ('QUARANTINE', 'AVAILABLE', 'RESERVED', 'IN_TRANSIT', 'DELIVERED', 'DISCARDED')),
    bank_id        UUID        NOT NULL,
    fridge_id      UUID,
    reservation_id UUID        REFERENCES reservation (id),
    discard_reason VARCHAR(30),
    discard_note   VARCHAR(200),
    version        BIGINT      NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- One unit per donation and component: a donation event sent twice with different ids creates nothing new.
    CONSTRAINT ux_blood_unit_donation_component UNIQUE (donation_id, component),
    CONSTRAINT ck_blood_unit_expiry CHECK (expires_at > collected_at),
    -- The invariants of the aggregate, repeated where no code path can skip them.
    CONSTRAINT ck_blood_unit_typed_when_usable
        CHECK (status IN ('QUARANTINE', 'DISCARDED') OR blood_type IS NOT NULL),
    CONSTRAINT ck_blood_unit_reservation
        CHECK ((status IN ('RESERVED', 'IN_TRANSIT', 'DELIVERED')) = (reservation_id IS NOT NULL)),
    CONSTRAINT ck_blood_unit_discard_reason CHECK ((status = 'DISCARDED') = (discard_reason IS NOT NULL))
);

-- FEFO reservation: SELECT … WHERE status = 'AVAILABLE' AND blood_type = ? AND component = ?
-- ORDER BY expires_at, id LIMIT ? FOR UPDATE SKIP LOCKED reads this index in order and stops at the limit.
CREATE INDEX ix_blood_unit_fefo ON blood_unit (blood_type, component, expires_at, id) WHERE status = 'AVAILABLE';
-- The units of a reservation (release, dispatch, delivery).
CREATE INDEX ix_blood_unit_reservation ON blood_unit (reservation_id) WHERE reservation_id IS NOT NULL;
-- The units of a fridge that an excursion blocks.
CREATE INDEX ix_blood_unit_fridge ON blood_unit (fridge_id) WHERE status IN ('AVAILABLE', 'RESERVED');
-- The expiry job.
CREATE INDEX ix_blood_unit_expiry ON blood_unit (expires_at) WHERE status IN ('QUARANTINE', 'AVAILABLE');
-- Lists and stock by site.
CREATE INDEX ix_blood_unit_bank_status ON blood_unit (bank_id, status, expires_at, id);

-- Which stocks are below their minimum right now: inventory.stock.critical is published when "critical" turns true
-- (one conditional statement, so only one transaction publishes) and never again until it was cleared.
CREATE TABLE stock_alert (
    bank_id    UUID        NOT NULL,
    blood_type VARCHAR(10) NOT NULL,
    component  VARCHAR(20) NOT NULL,
    critical   BOOLEAN     NOT NULL,
    version    BIGINT      NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (bank_id, blood_type, component)
);

-- Minimum stock (RF-23). One row holds the default and the version of the whole configuration (ETag of /thresholds).
CREATE TABLE threshold_config (
    id              SMALLINT PRIMARY KEY CHECK (id = 1),
    default_minimum INT      NOT NULL CHECK (default_minimum BETWEEN 0 AND 10000),
    version         BIGINT   NOT NULL DEFAULT 0,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO threshold_config (id, default_minimum) VALUES (1, 5);

-- A rule per blood type, for one bank or (bank_id NULL) for every bank.
CREATE TABLE stock_threshold (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    bank_id    UUID,
    blood_type VARCHAR(10) NOT NULL,
    minimum    INT         NOT NULL CHECK (minimum BETWEEN 0 AND 10000)
);

CREATE UNIQUE INDEX ux_stock_threshold_bank_type
    ON stock_threshold (COALESCE(bank_id, '00000000-0000-0000-0000-000000000000'::uuid), blood_type);
