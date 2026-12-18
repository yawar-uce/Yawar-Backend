package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.distribution.domain.Priority;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/** The answers of ms-inventory on the normal road, through RabbitMQ and the inbox. */
class InventoryAnswersIT extends AbstractDistributionIT {

    private static final String QUEUE = "distribution.inventory-events";

    @Autowired AmqpAdmin admin;

    @Test
    void theQueueExistsWithItsRetryAndDeadLetterQueues() {
        for (String queue : List.of(QUEUE, QUEUE + ".retry", QUEUE + ".dlq")) {
            assertThat(admin.getQueueInfo(queue)).as(queue).isNotNull();
        }
    }

    @Test
    void unitsReserved_makesTheRequestReservedWithItsUnits() {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);

        deliver(unitsReserved(request, reservation, 2));

        assertThat(row(request)).containsEntry("status", "RESERVED").containsEntry("pending_step", null);
        assertThat(jdbc.sql("SELECT count(*) FROM request_unit WHERE request_id = ?").param(request)
                .query(Long.class).single()).isEqualTo(2);
        assertThat(history(request)).containsExactly("null>PENDING:null", "PENDING>RESERVED:null");
        assertThat(jdbc.sql("SELECT actor FROM request_status_history WHERE to_status = 'RESERVED'")
                .query(String.class).single()).isEqualTo("system");
    }

    @Test
    void reservationRejected_rejectsTheRequestWithItsReason() {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);

        deliver(reservationRejected(request, reservation));

        assertThat(row(request)).containsEntry("status", "REJECTED")
                .containsEntry("status_reason", "INSUFFICIENT_STOCK").containsEntry("pending_step", null);
        assertThat(outbox("inventory.release")).as("nothing was held").isEmpty();
    }

    @Test
    void dispatchConfirmedAndUnitsDelivered_finishTheRequest() {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);
        deliver(unitsReserved(request, reservation, 2));
        waitingFor(request, "DISPATCH");

        deliver(unitsEvent("inventory.dispatch.confirmed", request, reservation));
        assertThat(statusOf(request)).isEqualTo("DISPATCHED");

        waitingFor(request, "DELIVER");
        deliver(unitsEvent("inventory.units.delivered", request, reservation));
        assertThat(statusOf(request)).isEqualTo("DELIVERED");
        assertThat(history(request)).containsExactly("null>PENDING:null", "PENDING>RESERVED:null",
                "RESERVED>DISPATCHED:null", "DISPATCHED>DELIVERED:null");
    }

    @Test
    void theSameEventThreeTimesHasOneEffect() {
        UUID request = create("quito-hcam", Priority.URGENT);
        UUID reservation = askReservation(request);
        Envelope event = unitsReserved(request, reservation, 2);

        publish(event);
        publish(event);
        publish(event);
        awaitInbox(event);
        // A later event of the same queue: the repeats were read before it.
        deliver(unitsReserved(request, UUID.randomUUID(), 2));
        await().during(Duration.ofSeconds(1)).atMost(PATIENCE).until(() -> inboxRows(event.eventId()) == 1);

        assertThat(history(request)).containsExactly("null>PENDING:null", "PENDING>RESERVED:null");
        assertThat(row(request)).containsEntry("version", 2L);
    }

    @Test
    void anEventAboutAReservationNobodyKnowsIsConsumedWithoutEffect() {
        UUID request = create("quito-hcam", Priority.URGENT);
        askReservation(request);

        deliver(unitsReserved(request, UUID.randomUUID(), 2));
        deliver(reservationRejected(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(row(request)).containsEntry("status", "PENDING").containsEntry("pending_step", "RESERVE");
    }

    @Test
    void anEventThatBreaksItsContractGoesToTheDeadLetterQueueAtOnce() {
        admin.purgeQueue(QUEUE + ".dlq");
        ObjectNode payload = JSON.createObjectNode().put("reservationId", "not-a-uuid");

        publish(envelope("inventory.units.reserved", UUID.randomUUID().toString(), payload));

        await().atMost(PATIENCE).until(() -> admin.getQueueInfo(QUEUE + ".dlq").getMessageCount() == 1);
    }

    private void waitingFor(UUID request, String step) {
        jdbc.sql("UPDATE distribution_request SET pending_step = ?, step_message_id = ?, step_actor = 'someone' "
                + "WHERE id = ?").params(step, UUID.randomUUID(), request).update();
    }
}
