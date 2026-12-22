package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.platform.envelope.Envelope;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/** The bad news of ms-inventory, through RabbitMQ: refused commands, lost units and released reservations. */
class SagaCompensationIT extends AbstractDistributionIT {

    @Autowired AmqpAdmin admin;

    /** A request whose given command is waiting for its answer. */
    private UUID waitingFor(String command) {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);
        if ("inventory.reserve".equals(command)) {
            return request;
        }
        deliver(unitsReserved(request, reservation, 2));
        if ("inventory.release".equals(command)) {
            requests.cancel(request, new HospitalCode("quito-hcam"), version(request));
            return request;
        }
        requests.dispatch(request, version(request));
        if ("inventory.deliver".equals(command)) {
            deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
            requests.deliver(request, version(request));
        }
        jdbc.sql("DELETE FROM outbox WHERE published_at IS NOT NULL").update();
        return request;
    }

    private static Envelope commandRejected(String command, UUID request, UUID reservation, String reason,
            String code) {
        return envelope("inventory.command.rejected", reservation.toString(), JSON.createObjectNode()
                .put("commandType", command).put("reservationId", reservation.toString())
                .put("requestId", request.toString()).put("reason", reason).put("code", code));
    }

    private static Envelope unitEvent(String type, UUID reservation) {
        ObjectNode payload = JSON.createObjectNode().put("unitId", UUID.randomUUID().toString())
                .put("bankId", UUID.randomUUID().toString()).put("bloodType", "O_NEG").put("component", "RBC")
                .put("inventory.unit.blocked".equals(type) ? "cause" : "reason",
                        "inventory.unit.blocked".equals(type) ? "MANUAL" : "DAMAGED").putNull("excursionId");
        payload.put("reservationId", reservation == null ? null : reservation.toString());
        return envelope(type, payload.path("unitId").asString(), payload);
    }

    @ParameterizedTest(name = "{0} refused with {2}")
    @CsvSource({
            "inventory.reserve,  RELEASED_BEFORE_RESERVED,  released-before-reserved,  CANCELLED,  0",
            "inventory.reserve,  UNIT_NOT_ELIGIBLE,         unit-expired,              PENDING,    0",
            "inventory.reserve,  UNIT_NOT_ELIGIBLE,         invalid-unit-transition,   PENDING,    0",
            "inventory.dispatch, UNIT_NOT_ELIGIBLE,         unit-expired,              PENDING,    1",
            "inventory.dispatch, UNIT_NOT_ELIGIBLE,         invalid-unit-transition,   PENDING,    1",
            "inventory.dispatch, INVALID_RESERVATION_STATE, invalid-reservation-state, PENDING,    1",
            "inventory.dispatch, RESERVATION_NOT_FOUND,     reservation-not-found,     PENDING,    0",
            "inventory.deliver,  UNIT_NOT_ELIGIBLE,         invalid-unit-transition,   FAILED,     0",
            "inventory.deliver,  INVALID_RESERVATION_STATE, invalid-reservation-state, FAILED,     0",
            "inventory.deliver,  RESERVATION_NOT_FOUND,     reservation-not-found,     PENDING,    0",
            "inventory.release,  UNIT_NOT_ELIGIBLE,         invalid-unit-transition,   FAILED,     1",
            "inventory.release,  INVALID_RESERVATION_STATE, invalid-reservation-state, DISPATCHED, 1"})
    void commandRejected_runsTheCompensationOfItsCode(String command, String reason, String code, String status,
            int releases) {
        UUID request = waitingFor(command);
        UUID reservation = (UUID) row(request).get("reservation_id");

        deliver(commandRejected(command, request, reservation, reason, code));

        assertThat(row(request)).containsEntry("status", status).containsEntry("pending_step", null);
        // The one of inventory.release is the cancellation itself.
        assertThat(outbox("inventory.release")).hasSize(releases);
        if ("PENDING".equals(status)) {
            UUID next = askReservation(request);
            assertThat(next).isNotEqualTo(reservation);
            assertThat(row(request)).containsEntry("attempts", 2);
        }
    }

    @Test
    void aCodeThatIsNotInTheTableGoesToTheDeadLetterQueue() {
        admin.purgeQueue("distribution.inventory-events.dlq");
        UUID request = waitingFor("inventory.reserve");
        UUID reservation = (UUID) row(request).get("reservation_id");

        publish(commandRejected("inventory.reserve", request, reservation, "SOMETHING", "something-new"));

        await().atMost(PATIENCE).until(
                () -> admin.getQueueInfo("distribution.inventory-events.dlq").getMessageCount() == 1);
        assertThat(row(request)).as("the timeout will close it").containsEntry("pending_step", "RESERVE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"inventory.unit.blocked", "inventory.unit.discarded"})
    void aLostUnitIsReleasedOnceAndReservedAgainWithANewReservation(String type) {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);
        deliver(unitsReserved(request, reservation, 2));
        Envelope lost = unitEvent(type, reservation);

        // What ms-inventory publishes for one loss, the unit event repeated.
        deliver(lost);
        deliver(reservationReleased(request, reservation, "UNIT_BLOCKED"));
        publish(lost);

        assertThat(row(request)).containsEntry("status", "PENDING").containsEntry("status_reason",
                type.endsWith("blocked") ? "UNIT_BLOCKED" : "UNIT_DISCARDED");
        assertThat(outbox("inventory.release")).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM request_unit").query(Long.class).single()).isZero();

        UUID second = askReservation(request);
        assertThat(second).isNotEqualTo(reservation);
        deliver(unitsReserved(request, second, 2));
        assertThat(history(request)).hasSize(4).last().isEqualTo("PENDING>RESERVED:null");
    }

    @Test
    void whenTheAttemptsRunOutTheRequestFails() {
        UUID request = create("quito-hcam", Priority.URGENT);
        for (int attempt = 1; attempt <= 2; attempt++) {   // max-attempts is 2 in the profile "it"
            UUID reservation = askReservation(request);
            deliver(unitsReserved(request, reservation, 2));
            deliver(unitEvent("inventory.unit.blocked", reservation));
        }

        assertThat(row(request)).containsEntry("status", "FAILED").containsEntry("status_reason", "UNIT_BLOCKED");
        assertThat(outbox("inventory.release")).hasSize(2);
        assertThat(dispatchJob.run().sent()).isZero();
    }

    @Test
    void expiredReservationsAreReservedAgainWithoutAReleaseAndNeverUseUpTheAttempts() {
        UUID request = create("quito-hcam", Priority.URGENT);
        for (int expiry = 1; expiry <= 3; expiry++) {   // max-attempts is 2 in the profile "it"
            UUID reservation = askReservation(request);
            deliver(unitsReserved(request, reservation, 2));

            deliver(reservationReleased(request, reservation, "EXPIRED"));

            assertThat(row(request)).containsEntry("status", "PENDING").containsEntry("attempts", 0)
                    .containsEntry("status_reason", "RESERVATION_EXPIRED");
        }
        assertThat(outbox("inventory.release")).isEmpty();

        // A real failure still counts: the second one is the last.
        for (String status : new String[] {"PENDING", "FAILED"}) {
            UUID reservation = askReservation(request);
            deliver(unitsReserved(request, reservation, 2));
            deliver(unitEvent("inventory.unit.blocked", reservation));
            assertThat(statusOf(request)).isEqualTo(status);
        }
    }

    @Test
    void aRequestThatNobodyAttendsEndsFailedAndItsUnitsAreReleased() {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID last = null;
        for (int expiry = 1; expiry <= 4; expiry++) {   // max-expiries is 4 by default
            assertThat(outbox("inventory.release")).as("before the expiry %d", expiry).isEmpty();
            last = askReservation(request);
            deliver(unitsReserved(request, last, 2));
            deliver(reservationReleased(request, last, "EXPIRED"));
        }

        assertThat(row(request)).containsEntry("status", "FAILED")
                .containsEntry("status_reason", "RESERVATION_ABANDONED").containsEntry("pending_step", null)
                .containsEntry("attempts", 0);
        assertThat(jdbc.sql("SELECT count(*) FROM request_unit WHERE request_id = ?").param(request)
                .query(Long.class).single()).isZero();
        assertThat(outbox("inventory.release")).singleElement()
                .extracting(release -> release.path("reservationId").asString()).isEqualTo(last.toString());
        assertThat(history(request)).last().isEqualTo("RESERVED>FAILED:RESERVATION_ABANDONED");
        assertThat(dispatchJob.run().sent()).as("it does not wait for a turn any more").isZero();
    }

    @Test
    void theAnswerToOurOwnReleaseAndUnitsNobodyReservedChangeNothing() {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);
        deliver(unitsReserved(request, reservation, 2));

        deliver(reservationReleased(request, reservation, "REQUESTED"));
        deliver(unitEvent("inventory.unit.blocked", null));
        deliver(unitEvent("inventory.unit.discarded", UUID.randomUUID()));

        assertThat(statusOf(request)).isEqualTo("RESERVED");
    }
}
