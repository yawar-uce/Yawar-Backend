package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.UnitStatus;
import ec.yawar.inventory.infrastructure.scheduling.ReservationTtlJob;
import ec.yawar.inventory.infrastructure.scheduling.UnitExpiryJob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The two scheduled jobs, called directly (their cron triggers are switched off in the it profile): unit expiry
 * (RF-21) and the time to live of reservations. Where a test needs "another replica is running", it holds the
 * advisory lock on a plain JDBC connection, so nothing depends on timing.
 */
class InventoryJobsIT extends AbstractInventoryIT {

    private static final UUID BANK = UUID.randomUUID();

    @Autowired UnitExpiryJob expiryJob;
    @Autowired ReservationTtlJob ttlJob;
    @Autowired ReservationService reservations;
    @Autowired DataSource dataSource;

    private boolean advisoryLock(Connection connection, String function, String name) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT " + function + "(hashtextextended(?, 0))")) {
            ps.setString(1, name);
            try (var rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    // --- expiry -------------------------------------------------------------------------------------------------

    @Test
    void expiredUnitsInQuarantineOrAvailableAreDiscardedAndAnnounced() {
        UUID expiredAvailable = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.PLATELETS, BANK,
                NOW.minusSeconds(60), null);
        UUID expiresNow = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.PLATELETS, BANK, NOW, null);
        UUID expiredUntyped = unit(UnitStatus.QUARANTINE, null, Component.WHOLE_BLOOD, BANK,
                NOW.minus(Duration.ofDays(1)), null);
        UUID fresh = available(BloodType.O_POS, Component.PLATELETS, BANK, 1);
        UUID expiredReserved = unit(UnitStatus.RESERVED, BloodType.O_POS, Component.PLATELETS, BANK,
                NOW.minusSeconds(60), null);
        UUID expiredInTransit = unit(UnitStatus.IN_TRANSIT, BloodType.O_POS, Component.PLATELETS, BANK,
                NOW.minusSeconds(60), null);

        UnitExpiryJob.Result result = expiryJob.run();

        assertThat(result.skipped()).isFalse();
        assertThat(result.expired()).isEqualTo(3);
        for (UUID expired : List.of(expiredAvailable, expiresNow, expiredUntyped)) {
            assertThat(unitRow(expired)).containsEntry("status", "DISCARDED")
                    .containsEntry("discard_reason", "EXPIRED").containsEntry("version", 1L);
        }
        assertThat(unitStatus(fresh)).isEqualTo("AVAILABLE");
        // A reserved unit is freed by the reservation's time to live first; one in transit is not ours any more.
        assertThat(unitStatus(expiredReserved)).isEqualTo("RESERVED");
        assertThat(unitStatus(expiredInTransit)).isEqualTo("IN_TRANSIT");
        List<JsonNode> events = outbox("inventory.unit.expired");
        assertThat(events).extracting(e -> e.get("unitId").asString()).containsExactlyInAnyOrder(
                expiredAvailable.toString(), expiresNow.toString(), expiredUntyped.toString());
        assertThat(events).allSatisfy(e -> assertThat(e.has("donorId")).isFalse());
    }

    @Test
    void aSecondRunFindsNothingLeft() {
        unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.RBC, BANK, NOW.minusSeconds(1), null);

        assertThat(expiryJob.run().expired()).isEqualTo(1);
        assertThat(expiryJob.run().expired()).isZero();
        assertThat(outboxCount("inventory.unit.expired")).isEqualTo(1);
    }

    @Test
    void aUnitExpiresWhenTheClockReachesItsExpiry() {
        UUID unit = available(BloodType.A_POS, Component.PLATELETS, BANK, 5);

        assertThat(expiryJob.run().expired()).isZero();
        moveClockTo(NOW.plus(Duration.ofDays(5)));
        assertThat(expiryJob.run().expired()).isEqualTo(1);

        assertThat(unitStatus(unit)).isEqualTo("DISCARDED");
    }

    @Test
    void moreUnitsThanOneBatchAreAllExpiredInOneRun() {
        jdbc.sql("INSERT INTO blood_unit (id, donation_id, donor_id, blood_type, component, collected_at, "
                + "expires_at, status, bank_id) SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), "
                + "'B_POS', 'RBC', ?::timestamptz - interval '50 days', ?::timestamptz - interval '1 day', "
                + "'AVAILABLE', ? FROM generate_series(1, 450)")
                .params(NOW.toString(), NOW.toString(), BANK).update();

        assertThat(expiryJob.run().expired()).isEqualTo(450);
        assertThat(jdbc.sql("SELECT count(*) FROM blood_unit WHERE status = 'DISCARDED'").query(Long.class).single())
                .isEqualTo(450);
    }

    @Test
    void whenAnotherReplicaHoldsTheLockTheJobIsSkippedAndNothingExpires() throws Exception {
        UUID unit = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.RBC, BANK, NOW.minusSeconds(1), null);

        try (Connection otherReplica = dataSource.getConnection()) {
            assertThat(advisoryLock(otherReplica, "pg_try_advisory_lock", UnitExpiryJob.LOCK_NAME)).isTrue();
            try {
                UnitExpiryJob.Result result = expiryJob.run();

                assertThat(result.skipped()).isTrue();
                assertThat(unitStatus(unit)).isEqualTo("AVAILABLE");
            } finally {
                advisoryLock(otherReplica, "pg_advisory_unlock", UnitExpiryJob.LOCK_NAME);
            }
        }

        assertThat(expiryJob.run().expired()).isEqualTo(1);
    }

    @Test
    void expiryThatTakesAStockBelowItsMinimumPublishesStockCriticalOnce() {
        defaultMinimum(2);
        available(BloodType.AB_NEG, Component.RBC, BANK, 30);
        available(BloodType.AB_NEG, Component.RBC, BANK, 30);
        unit(UnitStatus.AVAILABLE, BloodType.AB_NEG, Component.RBC, BANK, NOW.plusSeconds(60), null);

        // Three available, minimum two: fine.
        expiryJob.run();
        assertThat(outboxCount("inventory.stock.critical")).isZero();

        // One more is consumed by time: two left, still not below the minimum.
        moveClockTo(NOW.plusSeconds(120));
        expiryJob.run();
        assertThat(outboxCount("inventory.stock.critical")).isZero();

        // Thirty days later the other two expire: zero available, critical; later runs do not repeat the event.
        moveClockTo(NOW.plus(Duration.ofDays(31)));
        expiryJob.run();
        expiryJob.run();
        List<JsonNode> critical = outbox("inventory.stock.critical");
        assertThat(critical).hasSize(1);
        assertThat(critical.getFirst().get("bloodType").asString()).isEqualTo("AB_NEG");
        assertThat(critical.getFirst().get("available").asLong()).isZero();
        assertThat(critical.getFirst().get("minimum").asInt()).isEqualTo(2);
    }

    // --- reservation time to live -------------------------------------------------------------------------------

    @Test
    void aReservationThatIsNotDispatchedInTimeIsReleasedWithReasonExpired() {
        UUID unit = available(BloodType.O_POS, Component.RBC, BANK, 10);
        Reservation reservation = reservations.reserve(new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), null,
                BloodType.O_POS, Component.RBC, 1));

        moveClockTo(NOW.plus(Duration.ofMinutes(29)));
        assertThat(ttlJob.run().released()).isZero();
        assertThat(unitStatus(unit)).isEqualTo("RESERVED");

        moveClockTo(NOW.plus(Duration.ofMinutes(30)));
        assertThat(ttlJob.run().released()).isEqualTo(1);
        assertThat(ttlJob.run().released()).isZero();

        assertThat(unitStatus(unit)).isEqualTo("AVAILABLE");
        assertThat(reservationStatus(reservation.id())).isEqualTo("RELEASED");
        List<JsonNode> released = outbox("inventory.reservation.released");
        assertThat(released).hasSize(1);
        assertThat(released.getFirst().get("reason").asString()).isEqualTo("EXPIRED");
    }

    @Test
    void aDispatchedReservationIsNeverReleasedByTheSweep() {
        available(BloodType.O_POS, Component.RBC, BANK, 10);
        Reservation reservation = reservations.reserve(new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), null,
                BloodType.O_POS, Component.RBC, 1));
        reservations.confirmDispatch(reservation.id());

        moveClockTo(NOW.plus(Duration.ofHours(5)));

        assertThat(ttlJob.run().released()).isZero();
        assertThat(reservationStatus(reservation.id())).isEqualTo("DISPATCHED");
    }

    @Test
    void theSweepIsSkippedWhileAnotherReplicaHoldsItsLock() throws Exception {
        try (Connection otherReplica = dataSource.getConnection()) {
            assertThat(advisoryLock(otherReplica, "pg_try_advisory_lock", ReservationTtlJob.LOCK_NAME)).isTrue();
            try {
                assertThat(ttlJob.run().skipped()).isTrue();
            } finally {
                advisoryLock(otherReplica, "pg_advisory_unlock", ReservationTtlJob.LOCK_NAME);
            }
        }
        assertThat(ttlJob.run().skipped()).isFalse();
    }
}
