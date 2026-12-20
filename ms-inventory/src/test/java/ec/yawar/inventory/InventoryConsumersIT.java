package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import ec.yawar.platform.envelope.Envelope;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The consumers through a real RabbitMQ: the events of ms-appointments and ms-cold-chain (queue
 * {@code inventory.events}) and the saga commands of ms-distribution (queue {@code inventory.commands}), with the
 * idempotent inbox, the outbox answers and the dead-letter queues.
 *
 * <p>Delivery is awaited with Awaitility, never with sleeps: a message is done when its inbox row exists, because the
 * consumer writes that row in the same transaction as the effect.
 */
class InventoryConsumersIT extends AbstractInventoryIT {

    private static final String EVENTS_DLQ = "inventory.events.dlq";
    private static final String COMMANDS_DLQ = "inventory.commands.dlq";
    private static final UUID BANK = UUID.randomUUID();

    @Autowired AmqpAdmin admin;

    @BeforeEach
    void emptyTheDeadLetterQueues() {
        admin.purgeQueue(EVENTS_DLQ, false);
        admin.purgeQueue(COMMANDS_DLQ, false);
    }

    // --- messages of the other services, exactly as they publish them ------------------------------------------------

    private static Envelope donationRecorded(UUID donationId, UUID donorId, UUID pointId) {
        UUID appointment = UUID.randomUUID();
        ObjectNode p = JSON.createObjectNode();
        p.put("donationId", donationId.toString());
        p.put("appointmentId", appointment.toString());
        p.put("donorId", donorId.toString());
        p.put("pointId", pointId.toString());
        p.put("donatedAt", NOW.minusSeconds(600).toString());
        p.put("date", "2090-03-04");
        return envelope("appointments.donation.recorded", appointment.toString(), 2, "ms-appointments", p);
    }

    private static ObjectNode excursion(UUID excursionId, UUID fridgeId) {
        ObjectNode p = JSON.createObjectNode();
        p.put("excursionId", excursionId.toString());
        p.put("fridgeId", fridgeId.toString());
        p.put("label", "Fridge 1");
        p.put("locationId", UUID.randomUUID().toString());
        p.put("startedAt", NOW.minusSeconds(1800).toString());
        return p;
    }

    private static Envelope excursionDetected(UUID excursionId, UUID fridgeId) {
        ObjectNode p = excursion(excursionId, fridgeId);
        p.put("exceededAt", NOW.minusSeconds(60).toString());
        p.put("allowedSeconds", 1200);
        p.put("temperature", 9.4);
        p.put("rangeMin", 2.0);
        p.put("rangeMax", 6.0);
        p.put("detectedAt", NOW.toString());
        p.put("detectedLate", false);
        return envelope("coldchain.excursion.detected", excursionId.toString(), 2, "ms-cold-chain", p);
    }

    private static Envelope excursionClosed(UUID excursionId, UUID fridgeId, boolean exceededAllowedTime) {
        ObjectNode p = excursion(excursionId, fridgeId);
        p.put("endedAt", NOW.toString());
        p.put("durationSeconds", 1800);
        p.put("exceededAllowedTime", exceededAllowedTime);
        p.put("minTemperature", 4.0);
        p.put("maxTemperature", 9.4);
        return envelope("coldchain.excursion.closed", excursionId.toString(), 3, "ms-cold-chain", p);
    }

    private static Envelope command(String routingKey, UUID reservationId, ObjectNode payload) {
        payload.put("reservationId", reservationId.toString());
        return envelope(routingKey, reservationId.toString(), 0, "ms-distribution", payload);
    }

    private static Envelope reserve(UUID reservationId, BloodType type, Component component, int quantity) {
        ObjectNode p = JSON.createObjectNode();
        p.put("requestId", UUID.randomUUID().toString());
        p.put("bloodType", type.name());
        p.put("component", component.name());
        p.put("quantity", quantity);
        return command("inventory.reserve", reservationId, p);
    }

    private static Envelope simple(String routingKey, UUID reservationId) {
        return command(routingKey, reservationId, JSON.createObjectNode());
    }

    private List<Map<String, Object>> unitsOfDonation(UUID donationId) {
        return jdbc.sql("SELECT status, blood_type, component, bank_id, donor_id, version FROM blood_unit "
                + "WHERE donation_id = ?").param(donationId).query().listOfRows();
    }

    private void awaitDeadLetter(String dlq) {
        await().atMost(PATIENCE).until(() -> {
            var info = admin.getQueueInfo(dlq);
            return info != null && info.getMessageCount() > 0;
        });
    }

    // --- donation → unit ----------------------------------------------------------------------------------------

    @Test
    void aRecordedDonationCreatesOneUnitInQuarantine() {
        UUID donation = UUID.randomUUID();
        UUID donor = UUID.randomUUID();
        Envelope event = donationRecorded(donation, donor, BANK);

        publish(EVENTS, event);
        awaitInbox(event);

        List<Map<String, Object>> units = unitsOfDonation(donation);
        assertThat(units).hasSize(1);
        assertThat(units.getFirst()).containsEntry("status", "QUARANTINE").containsEntry("component", "WHOLE_BLOOD")
                .containsEntry("bank_id", BANK).containsEntry("donor_id", donor);
        assertThat(units.getFirst().get("blood_type")).isNull();
        // Announced without the donor: the unit id, the donation id and product data only (LOPDP).
        JsonNode registered = outbox("inventory.unit.registered").getFirst();
        assertThat(registered.get("donationId").asString()).isEqualTo(donation.toString());
        assertThat(registered.get("status").asString()).isEqualTo("QUARANTINE");
        assertThat(registered.has("donorId")).isFalse();
        assertThat(registered.toString()).doesNotContain(donor.toString());
    }

    @Test
    void theSameDonationEventDeliveredThreeTimesCreatesOneUnit() {
        UUID donation = UUID.randomUUID();
        Envelope event = donationRecorded(donation, UUID.randomUUID(), BANK);

        publish(EVENTS, event);
        publish(EVENTS, event);
        publish(EVENTS, event);
        awaitInbox(event);
        // A later message on the same queue proves the three copies were all consumed.
        Envelope marker = donationRecorded(UUID.randomUUID(), UUID.randomUUID(), BANK);
        publish(EVENTS, marker);
        awaitInbox(marker);

        assertThat(unitsOfDonation(donation)).hasSize(1);
        assertThat(inboxRows(event.eventId())).isEqualTo(1);
        assertThat(outbox("inventory.unit.registered")).filteredOn(
                e -> e.get("donationId").asString().equals(donation.toString())).hasSize(1);
    }

    @Test
    void theSameDonationSentAgainWithAnotherEventIdCreatesNothingNew() {
        UUID donation = UUID.randomUUID();
        UUID donor = UUID.randomUUID();
        Envelope first = donationRecorded(donation, donor, BANK);
        Envelope resent = donationRecorded(donation, donor, BANK);

        publish(EVENTS, first);
        awaitInbox(first);
        publish(EVENTS, resent);
        awaitInbox(resent);

        assertThat(unitsOfDonation(donation)).hasSize(1);
    }

    // --- cold chain → quarantine --------------------------------------------------------------------------------

    @Test
    void anExcursionQuarantinesTheUnitsOfThatFridgeOnly() {
        UUID fridge = UUID.randomUUID();
        UUID inFridge = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.RBC, BANK,
                NOW.plus(Duration.ofDays(9)), fridge);
        UUID reservedInFridge = unit(UnitStatus.RESERVED, BloodType.O_POS, Component.RBC, BANK,
                NOW.plus(Duration.ofDays(9)), fridge);
        UUID reservation = (UUID) unitRow(reservedInFridge).get("reservation_id");
        UUID elsewhere = unit(UnitStatus.AVAILABLE, BloodType.O_POS, Component.RBC, BANK,
                NOW.plus(Duration.ofDays(9)), UUID.randomUUID());
        UUID noFridge = available(BloodType.O_POS, Component.RBC, BANK, 9);
        UUID excursionId = UUID.randomUUID();
        Envelope event = excursionDetected(excursionId, fridge);

        publish(EVENTS, event);
        awaitInbox(event);

        assertThat(unitStatus(inFridge)).isEqualTo("QUARANTINE");
        assertThat(unitRow(reservedInFridge)).containsEntry("status", "QUARANTINE");
        assertThat(unitRow(reservedInFridge).get("reservation_id")).isNull();
        assertThat(unitStatus(elsewhere)).isEqualTo("AVAILABLE");
        assertThat(unitStatus(noFridge)).isEqualTo("AVAILABLE");
        // The reservation lost its only unit: it is released, with the reason that tells the saga why.
        assertThat(reservationStatus(reservation)).isEqualTo("RELEASED");
        assertThat(outbox("inventory.reservation.released").getFirst().get("reason").asString())
                .isEqualTo("UNIT_BLOCKED");
        List<JsonNode> blocked = outbox("inventory.unit.blocked");
        assertThat(blocked).hasSize(2).allSatisfy(e -> {
            assertThat(e.get("cause").asString()).isEqualTo("COLD_CHAIN_EXCURSION");
            assertThat(e.get("excursionId").asString()).isEqualTo(excursionId.toString());
        });
        assertThat(blocked).filteredOn(e -> e.hasNonNull("reservationId")).hasSize(1);
    }

    @Test
    void theClosedEventBlocksOnlyWhenTheAllowedTimeWasExceededAndRepeatingChangesNothing() {
        UUID fridge = UUID.randomUUID();
        UUID unit = unit(UnitStatus.AVAILABLE, BloodType.A_POS, Component.PLASMA, BANK,
                NOW.plus(Duration.ofDays(90)), fridge);
        UUID excursionId = UUID.randomUUID();

        Envelope harmless = excursionClosed(UUID.randomUUID(), fridge, false);
        publish(EVENTS, harmless);
        awaitInbox(harmless);
        assertThat(unitStatus(unit)).isEqualTo("AVAILABLE");

        Envelope detected = excursionDetected(excursionId, fridge);
        Envelope closed = excursionClosed(excursionId, fridge, true);
        publish(EVENTS, detected);
        publish(EVENTS, closed);
        awaitInbox(detected, closed);

        assertThat(unitRow(unit)).containsEntry("status", "QUARANTINE").containsEntry("version", 1L);
        assertThat(outboxCount("inventory.unit.blocked")).isEqualTo(1);
    }

    // --- saga commands ------------------------------------------------------------------------------------------

    @Test
    void theSagaReservesDispatchesAndDeliversThroughCommands() {
        UUID early = available(BloodType.B_POS, Component.RBC, BANK, 3);
        UUID late = available(BloodType.B_POS, Component.RBC, BANK, 8);
        available(BloodType.B_POS, Component.RBC, BANK, 20);
        UUID reservation = UUID.randomUUID();

        Envelope reserve = reserve(reservation, BloodType.B_POS, Component.RBC, 2);
        publish(COMMANDS, reserve);
        awaitInbox(reserve);
        assertThat(reservationStatus(reservation)).isEqualTo("CONFIRMED");
        assertThat(unitsOf(reservation)).containsExactly(early, late);
        assertThat(outbox("inventory.units.reserved").getFirst().get("reservationId").asString())
                .isEqualTo(reservation.toString());

        Envelope dispatch = simple("inventory.dispatch", reservation);
        publish(COMMANDS, dispatch);
        awaitInbox(dispatch);
        assertThat(List.of(unitStatus(early), unitStatus(late))).containsOnly("IN_TRANSIT");

        Envelope deliver = simple("inventory.deliver", reservation);
        publish(COMMANDS, deliver);
        awaitInbox(deliver);
        assertThat(List.of(unitStatus(early), unitStatus(late))).containsOnly("DELIVERED");
        assertThat(reservationStatus(reservation)).isEqualTo("DELIVERED");
        assertThat(outboxCount("inventory.dispatch.confirmed")).isEqualTo(1);
        assertThat(outboxCount("inventory.units.delivered")).isEqualTo(1);
    }

    @Test
    void aReserveWithoutEnoughStockIsAnsweredWithARejectionAndTheReleaseCompensates() {
        UUID only = available(BloodType.AB_NEG, Component.PLASMA, BANK, 30);
        UUID tooMany = UUID.randomUUID();
        UUID fits = UUID.randomUUID();

        Envelope rejected = reserve(tooMany, BloodType.AB_NEG, Component.PLASMA, 2);
        Envelope confirmed = reserve(fits, BloodType.AB_NEG, Component.PLASMA, 1);
        publish(COMMANDS, rejected);
        publish(COMMANDS, confirmed);
        awaitInbox(rejected, confirmed);
        assertThat(reservationStatus(tooMany)).isEqualTo("REJECTED");
        assertThat(reservationStatus(fits)).isEqualTo("CONFIRMED");
        assertThat(outbox("inventory.reservation.rejected").getFirst().get("reservationId").asString())
                .isEqualTo(tooMany.toString());

        Envelope release = simple("inventory.release", fits);
        publish(COMMANDS, release);
        awaitInbox(release);
        assertThat(unitStatus(only)).isEqualTo("AVAILABLE");
        assertThat(reservationStatus(fits)).isEqualTo("RELEASED");
    }

    @Test
    void theSameReserveCommandDeliveredThreeTimesReservesOnce() {
        available(BloodType.O_NEG, Component.RBC, BANK, 3);
        available(BloodType.O_NEG, Component.RBC, BANK, 4);
        available(BloodType.O_NEG, Component.RBC, BANK, 5);
        UUID reservation = UUID.randomUUID();
        Envelope reserve = reserve(reservation, BloodType.O_NEG, Component.RBC, 1);
        // The same command sent again by the saga with a new message id: deduplicated by reservation id.
        Envelope resent = reserve(reservation, BloodType.O_NEG, Component.RBC, 1);

        publish(COMMANDS, reserve);
        publish(COMMANDS, reserve);
        publish(COMMANDS, reserve);
        publish(COMMANDS, resent);
        awaitInbox(reserve, resent);

        assertThat(unitsOf(reservation)).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM blood_unit WHERE status = 'RESERVED'").query(Long.class).single())
                .isEqualTo(1);
        assertThat(outboxCount("inventory.units.reserved")).isEqualTo(1);
        assertThat(inboxRows(reserve.eventId())).isEqualTo(1);
    }

    // --- commands that break a business rule: answered with inventory.command.rejected, never dead-lettered -----

    private List<JsonNode> rejectionsOf(UUID reservationId) {
        return outbox("inventory.command.rejected").stream()
                .filter(e -> e.get("reservationId").asString().equals(reservationId.toString())).toList();
    }

    private long deadLettered(String dlq) {
        var info = admin.getQueueInfo(dlq);
        return info == null ? 0 : info.getMessageCount();
    }

    /** The command left the queue one way or the other: consumed (inbox row) or dead-lettered. */
    private void awaitSettled(Envelope command) {
        await().atMost(PATIENCE)
                .until(() -> inboxRows(command.eventId()) > 0 || deadLettered(COMMANDS_DLQ) > 0);
    }

    @Test
    void aCommandThatBreaksABusinessRuleIsAnsweredThroughTheOutboxAndNotDeadLettered() {
        UUID unknownReservation = UUID.randomUUID();
        Envelope dispatch = simple("inventory.dispatch", unknownReservation);

        publish(COMMANDS, dispatch);
        awaitSettled(dispatch);

        List<JsonNode> rejections = rejectionsOf(unknownReservation);
        assertThat(rejections).hasSize(1);
        JsonNode rejection = rejections.getFirst();
        assertThat(rejection.get("commandType").asString()).isEqualTo("inventory.dispatch");
        assertThat(rejection.get("reason").asString()).isEqualTo("RESERVATION_NOT_FOUND");
        assertThat(rejection.get("code").asString()).isEqualTo("reservation-not-found");
        assertThat(rejection.hasNonNull("requestId")).isFalse();
        // Consumed like any handled message: its inbox row exists and nothing went to the dead-letter queue.
        assertThat(inboxRows(dispatch.eventId())).isEqualTo(1);
        assertThat(deadLettered(COMMANDS_DLQ)).isZero();
    }

    @Test
    void aRejectedCommandIsAnsweredOncePerEventId() {
        UUID unknownReservation = UUID.randomUUID();
        // The saga sends the same command three times, each with its own message id: three answers.
        Envelope first = simple("inventory.deliver", unknownReservation);
        Envelope second = simple("inventory.deliver", unknownReservation);
        Envelope third = simple("inventory.deliver", unknownReservation);
        publish(COMMANDS, first);
        publish(COMMANDS, second);
        publish(COMMANDS, third);
        awaitSettled(first);
        awaitSettled(second);
        awaitSettled(third);
        assertThat(rejectionsOf(unknownReservation)).hasSize(3)
                .allSatisfy(e -> assertThat(e.get("reason").asString()).isEqualTo("RESERVATION_NOT_FOUND"));

        // The broker delivers one of them again (same message id) twice more: the inbox drops both copies.
        publish(COMMANDS, first);
        publish(COMMANDS, first);
        // A later command on the same single-consumer queue proves the two copies were consumed before it.
        UUID other = UUID.randomUUID();
        Envelope marker = simple("inventory.dispatch", other);
        publish(COMMANDS, marker);
        awaitSettled(marker);

        assertThat(rejectionsOf(other)).hasSize(1);
        assertThat(rejectionsOf(unknownReservation)).hasSize(3);
        assertThat(inboxRows(first.eventId())).isEqualTo(1);
        assertThat(deadLettered(COMMANDS_DLQ)).isZero();
    }

    @Test
    void aCommandWithAMalformedPayloadIsStillDeadLetteredAndNotAnswered() {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("reservationId", "not-a-uuid");
        Envelope malformed = envelope("inventory.dispatch", UUID.randomUUID().toString(), 0, "ms-distribution",
                payload);

        publish(COMMANDS, malformed);
        awaitSettled(malformed);

        // There is no reservation to answer about: the message is poison, not a business refusal.
        assertThat(deadLettered(COMMANDS_DLQ)).isEqualTo(1);
        assertThat(inboxRows(malformed.eventId())).isZero();
        assertThat(outboxCount("inventory.command.rejected")).isZero();
    }

    @Test
    void commandsOutOfOrderAreRejectedWithTheRequestOfTheReservationAndChangeNothing() {
        UUID unit = available(BloodType.A_NEG, Component.RBC, BANK, 6);
        UUID reservation = UUID.randomUUID();
        Envelope reserve = reserve(reservation, BloodType.A_NEG, Component.RBC, 1);
        publish(COMMANDS, reserve);
        awaitInbox(reserve);
        String requestId = jdbc.sql("SELECT request_id FROM reservation WHERE id = ?").param(reservation)
                .query(UUID.class).single().toString();
        long unitVersion = (Long) unitRow(unit).get("version");

        // Delivered before it was dispatched.
        Envelope earlyDeliver = simple("inventory.deliver", reservation);
        publish(COMMANDS, earlyDeliver);
        awaitSettled(earlyDeliver);
        assertThat(rejectionsOf(reservation)).extracting(e -> e.get("commandType").asString())
                .containsExactly("inventory.deliver");
        assertThat(unitRow(unit)).containsEntry("status", "RESERVED").containsEntry("version", unitVersion);
        assertThat(reservationStatus(reservation)).isEqualTo("CONFIRMED");

        // Released after it was dispatched.
        Envelope dispatch = simple("inventory.dispatch", reservation);
        publish(COMMANDS, dispatch);
        awaitInbox(dispatch);
        long dispatchedVersion = (Long) unitRow(unit).get("version");
        Envelope lateRelease = simple("inventory.release", reservation);
        publish(COMMANDS, lateRelease);
        awaitSettled(lateRelease);
        assertThat(unitRow(unit)).containsEntry("status", "IN_TRANSIT").containsEntry("version", dispatchedVersion);
        assertThat(reservationStatus(reservation)).isEqualTo("DISPATCHED");

        List<JsonNode> rejections = rejectionsOf(reservation);
        assertThat(rejections).extracting(e -> e.get("commandType").asString())
                .containsExactlyInAnyOrder("inventory.deliver", "inventory.release");
        assertThat(rejections).allSatisfy(e -> {
            assertThat(e.get("reason").asString()).isEqualTo("INVALID_RESERVATION_STATE");
            assertThat(e.get("code").asString()).isEqualTo("invalid-reservation-state");
            assertThat(e.get("requestId").asString()).isEqualTo(requestId);
        });
        assertThat(outboxCount("inventory.reservation.released")).isZero();
        assertThat(outboxCount("inventory.units.delivered")).isZero();
        assertThat(inboxRows(earlyDeliver.eventId())).isEqualTo(1);
        assertThat(inboxRows(lateRelease.eventId())).isEqualTo(1);
        assertThat(deadLettered(COMMANDS_DLQ)).isZero();
    }

    @Test
    void aReserveThatArrivesAfterItsReleaseIsRejectedAndHoldsNoUnit() {
        UUID unit = available(BloodType.B_NEG, Component.RBC, BANK, 6);
        UUID reservation = UUID.randomUUID();
        Envelope release = simple("inventory.release", reservation);
        Envelope reserve = reserve(reservation, BloodType.B_NEG, Component.RBC, 1);

        // Two sends keep their order only on one channel, and the template may use two: the reserve leaves once the
        // release has been handled, so that it really arrives after it. Both are consumed, so their inbox rows are
        // awaited: a dead letter left by another test must not end the wait early.
        publish(COMMANDS, release);
        awaitInbox(release);
        publish(COMMANDS, reserve);
        awaitInbox(reserve);

        assertThat(unitStatus(unit)).isEqualTo("AVAILABLE");
        List<JsonNode> rejections = rejectionsOf(reservation);
        assertThat(rejections).hasSize(1);
        JsonNode rejection = rejections.getFirst();
        assertThat(rejection.get("commandType").asString()).isEqualTo("inventory.reserve");
        assertThat(rejection.get("reason").asString()).isEqualTo("RELEASED_BEFORE_RESERVED");
        assertThat(rejection.get("code").asString()).isEqualTo("released-before-reserved");
        // The saga gets its own request back: the tombstone does not know it, the command does.
        assertThat(rejection.get("requestId").asString())
                .isEqualTo(reserve.payload().get("requestId").asString());
        assertThat(outboxCount("inventory.units.reserved")).isZero();
        assertThat(outboxCount("inventory.reservation.rejected")).isZero();
        assertThat(inboxRows(reserve.eventId())).isEqualTo(1);
        assertThat(deadLettered(COMMANDS_DLQ)).isZero();
    }

    // --- poison messages ----------------------------------------------------------------------------------------

    @Test
    void aCommandThatBreaksItsContractGoesToTheDeadLetterQueueAndTheQueueKeepsWorking() {
        ObjectNode bad = JSON.createObjectNode();
        bad.put("requestId", UUID.randomUUID().toString());
        bad.put("bloodType", "Z_POS");
        bad.put("component", "RBC");
        bad.put("quantity", 1);
        Envelope poison = command("inventory.reserve", UUID.randomUUID(), bad);
        available(BloodType.O_POS, Component.RBC, BANK, 3);
        UUID reservation = UUID.randomUUID();
        Envelope good = reserve(reservation, BloodType.O_POS, Component.RBC, 1);

        publish(COMMANDS, poison);
        publish(COMMANDS, good);

        awaitDeadLetter(COMMANDS_DLQ);
        awaitInbox(good);
        assertThat(inboxRows(poison.eventId())).isZero();
        assertThat(reservationStatus(reservation)).isEqualTo("CONFIRMED");
    }

    @Test
    void aBodyThatIsNotAnEnvelopeIsDeadLettered() {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        rabbit.send(EVENTS, "appointments.donation.recorded",
                new Message("{\"not\":\"an envelope\"}".getBytes(StandardCharsets.UTF_8), props));
        awaitDeadLetter(EVENTS_DLQ);
    }
}
