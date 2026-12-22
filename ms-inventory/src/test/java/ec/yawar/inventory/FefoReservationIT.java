package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.RejectionReason;
import ec.yawar.inventory.domain.Reservation.Status;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * FEFO reservation against a real PostgreSQL (RN-05, RN-06): the unit that expires first goes first, expired units
 * are never taken, a reservation is all or nothing, and every command is idempotent by reservation id.
 */
class FefoReservationIT extends AbstractInventoryIT {

    private static final UUID QUITO = UUID.randomUUID();
    private static final UUID CUENCA = UUID.randomUUID();

    @Autowired ReservationService reservations;

    private static ReserveRequest request(UUID bank, BloodType type, Component component, int quantity) {
        return new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), bank, type, component, quantity);
    }

    @Test
    void theUnitsThatExpireFirstAreReservedFirst() {
        UUID in10 = available(BloodType.O_POS, Component.RBC, QUITO, 10);
        UUID in2 = available(BloodType.O_POS, Component.RBC, QUITO, 2);
        UUID in30 = available(BloodType.O_POS, Component.RBC, QUITO, 30);
        UUID in5 = available(BloodType.O_POS, Component.RBC, CUENCA, 5);

        Reservation reservation = reservations.reserve(request(null, BloodType.O_POS, Component.RBC, 3));

        assertThat(reservation.status()).isEqualTo(Status.CONFIRMED);
        assertThat(reservation.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
        assertThat(unitsOf(reservation.id())).containsExactly(in2, in5, in10);
        assertThat(unitStatus(in30)).isEqualTo("AVAILABLE");
        // The event lists the units in the same FEFO order.
        JsonNode event = outbox("inventory.units.reserved").getFirst();
        List<String> ids = new ArrayList<>();
        event.get("units").forEach(unit -> ids.add(unit.get("unitId").asString()));
        assertThat(ids).containsExactly(in2.toString(), in5.toString(), in10.toString());
        assertThat(event.get("reservationId").asString()).isEqualTo(reservation.id().toString());
        assertThat(event.get("quantity").asInt()).isEqualTo(3);
        assertThat(event.has("donorId")).isFalse();
    }

    @Test
    void onlyUnitsOfTheTypeComponentAndBankAskedForAreTaken() {
        available(BloodType.O_NEG, Component.RBC, QUITO, 1);
        available(BloodType.O_POS, Component.PLASMA, QUITO, 1);
        available(BloodType.O_POS, Component.RBC, CUENCA, 1);
        UUID wanted = available(BloodType.O_POS, Component.RBC, QUITO, 20);

        Reservation reservation = reservations.reserve(request(QUITO, BloodType.O_POS, Component.RBC, 1));

        assertThat(unitsOf(reservation.id())).containsExactly(wanted);
    }

    @Test
    void unitsThatAreNotAvailableOrAlreadyExpiredAreNeverReserved() {
        unit(UnitStatus.QUARANTINE, BloodType.A_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(3)), null);
        unit(UnitStatus.RESERVED, BloodType.A_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(3)), null);
        unit(UnitStatus.DISCARDED, BloodType.A_POS, Component.RBC, QUITO, NOW.plus(Duration.ofDays(3)), null);
        // Expired but not yet swept by the job: still AVAILABLE in the table.
        UUID expired = unit(UnitStatus.AVAILABLE, BloodType.A_POS, Component.RBC, QUITO, NOW.minusSeconds(1), null);
        UUID expiresNow = unit(UnitStatus.AVAILABLE, BloodType.A_POS, Component.RBC, QUITO, NOW, null);

        Reservation reservation = reservations.reserve(request(null, BloodType.A_POS, Component.RBC, 1));

        assertThat(reservation.status()).isEqualTo(Status.REJECTED);
        assertThat(unitStatus(expired)).isEqualTo("AVAILABLE");
        assertThat(unitStatus(expiresNow)).isEqualTo("AVAILABLE");
    }

    @Test
    void aReservationIsAllOrNothing() {
        UUID first = available(BloodType.B_NEG, Component.PLATELETS, QUITO, 1);
        UUID second = available(BloodType.B_NEG, Component.PLATELETS, QUITO, 2);

        Reservation reservation = reservations.reserve(request(null, BloodType.B_NEG, Component.PLATELETS, 3));

        assertThat(reservation.status()).isEqualTo(Status.REJECTED);
        assertThat(reservation.rejectionReason()).isEqualTo(RejectionReason.INSUFFICIENT_STOCK);
        assertThat(unitRow(first)).containsEntry("status", "AVAILABLE").containsEntry("version", 0L);
        assertThat(unitRow(second)).containsEntry("status", "AVAILABLE").containsEntry("version", 0L);
        assertThat(reservationStatus(reservation.id())).isEqualTo("REJECTED");
        assertThat(outboxCount("inventory.units.reserved")).isZero();
        JsonNode rejected = outbox("inventory.reservation.rejected").getFirst();
        assertThat(rejected.get("reason").asString()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(rejected.get("quantity").asInt()).isEqualTo(3);
    }

    @Test
    void theSameReserveTwiceReservesOnceAndPublishesOnce() {
        available(BloodType.AB_POS, Component.RBC, QUITO, 1);
        available(BloodType.AB_POS, Component.RBC, QUITO, 2);
        ReserveRequest request = request(null, BloodType.AB_POS, Component.RBC, 1);

        Reservation first = reservations.reserve(request);
        Reservation again = reservations.reserve(request);

        assertThat(again.status()).isEqualTo(Status.CONFIRMED);
        assertThat(again.id()).isEqualTo(first.id());
        assertThat(unitsOf(request.reservationId())).hasSize(1);
        assertThat(outboxCount("inventory.units.reserved")).isEqualTo(1);
    }

    @Test
    void releasingGivesTheUnitsBackAndIsIdempotent() {
        UUID unit = available(BloodType.A_NEG, Component.RBC, QUITO, 4);
        Reservation reservation = reservations.reserve(request(null, BloodType.A_NEG, Component.RBC, 1));
        assertThat(unitRow(unit)).containsEntry("status", "RESERVED").containsEntry("version", 1L);

        reservations.release(reservation.id());
        reservations.release(reservation.id());

        assertThat(unitRow(unit)).containsEntry("status", "AVAILABLE").containsEntry("version", 2L);
        assertThat(unitRow(unit).get("reservation_id")).isNull();
        assertThat(reservationStatus(reservation.id())).isEqualTo("RELEASED");
        List<JsonNode> released = outbox("inventory.reservation.released");
        assertThat(released).hasSize(1);
        assertThat(released.getFirst().get("reason").asString()).isEqualTo("REQUESTED");
        assertThat(released.getFirst().get("unitIds").get(0).asString()).isEqualTo(unit.toString());
    }

    @Test
    void aReleaseThatArrivesBeforeItsReserveMakesTheLateReserveANoOp() {
        UUID unit = available(BloodType.A_NEG, Component.RBC, QUITO, 4);
        ReserveRequest request = request(null, BloodType.A_NEG, Component.RBC, 1);

        reservations.release(request.reservationId());
        Reservation late = reservations.reserve(request);

        assertThat(late.isTombstone()).isTrue();
        assertThat(unitStatus(unit)).isEqualTo("AVAILABLE");
        assertThat(outboxCount("inventory.units.reserved")).isZero();
    }

    @Test
    void dispatchAndDeliveryMoveTheUnitsAndAreIdempotent() {
        UUID a = available(BloodType.O_POS, Component.RBC, QUITO, 4);
        UUID b = available(BloodType.O_POS, Component.RBC, QUITO, 6);
        Reservation reservation = reservations.reserve(request(null, BloodType.O_POS, Component.RBC, 2));

        reservations.confirmDispatch(reservation.id());
        reservations.confirmDispatch(reservation.id());
        assertThat(List.of(unitStatus(a), unitStatus(b))).containsOnly("IN_TRANSIT");
        assertThat(reservationStatus(reservation.id())).isEqualTo("DISPATCHED");

        reservations.confirmDelivery(reservation.id());
        reservations.confirmDelivery(reservation.id());
        assertThat(List.of(unitStatus(a), unitStatus(b))).containsOnly("DELIVERED");
        assertThat(reservationStatus(reservation.id())).isEqualTo("DELIVERED");
        assertThat(outboxCount("inventory.dispatch.confirmed")).isEqualTo(1);
        assertThat(outboxCount("inventory.units.delivered")).isEqualTo(1);
    }
}
