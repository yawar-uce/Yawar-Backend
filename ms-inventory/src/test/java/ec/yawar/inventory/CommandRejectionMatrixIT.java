package ec.yawar.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The rejection matrix of the dispatch saga: for every command of ms-distribution ({@code inventory.reserve},
 * {@code inventory.release}, {@code inventory.dispatch}, {@code inventory.deliver}) and every business rule it can
 * break, exactly one {@code inventory.command.rejected} with its {@code commandType}, {@code reason} and
 * {@code code}, nothing changed, nothing dead-lettered, and no second answer when the broker delivers the same
 * message (same {@code eventId}) again. Through the real RabbitMQ, consumer, inbox and outbox.
 *
 * <p>The one cell that cannot be reached through a broker is a reserve whose FEFO pick holds a unit that cannot be
 * reserved: the pick only takes AVAILABLE, unexpired rows under a lock, so that needs a race. It is covered in
 * {@code ReservationServiceTest.aReserveWithAUnitThatCannotBeReservedIsRejectedAndWritesNothing}.
 */
class CommandRejectionMatrixIT extends AbstractInventoryIT {

    private static final String COMMANDS_DLQ = "inventory.commands.dlq";
    private static final String REJECTED = "inventory.command.rejected";
    private static final String RESERVE = "inventory.reserve";
    private static final String RELEASE = "inventory.release";
    private static final String DISPATCH = "inventory.dispatch";
    private static final String DELIVER = "inventory.deliver";
    private static final UUID BANK = UUID.randomUUID();
    private static final Instant GOOD_EXPIRY = NOW.plus(Duration.ofDays(9));

    /** One cell of the matrix: the command, the rule it breaks and the answer the saga must get. */
    enum Violation {
        RESERVE_AFTER_ITS_RELEASE(RESERVE, "RELEASED_BEFORE_RESERVED", "released-before-reserved"),

        RELEASE_AFTER_THE_DISPATCH(RELEASE, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        RELEASE_AFTER_THE_DELIVERY(RELEASE, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        RELEASE_WITH_A_UNIT_THAT_IS_NOT_RESERVED(RELEASE, "UNIT_NOT_ELIGIBLE", "invalid-unit-transition"),

        DISPATCH_OF_AN_UNKNOWN_RESERVATION(DISPATCH, "RESERVATION_NOT_FOUND", "reservation-not-found"),
        DISPATCH_OF_A_REJECTED_RESERVATION(DISPATCH, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        DISPATCH_OF_A_RELEASED_RESERVATION(DISPATCH, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        DISPATCH_WITH_FEWER_UNITS_THAN_RESERVED(DISPATCH, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        DISPATCH_WITH_AN_EXPIRED_UNIT(DISPATCH, "UNIT_NOT_ELIGIBLE", "unit-expired"),
        DISPATCH_WITH_A_UNIT_THAT_IS_NOT_RESERVED(DISPATCH, "UNIT_NOT_ELIGIBLE", "invalid-unit-transition"),

        DELIVER_OF_AN_UNKNOWN_RESERVATION(DELIVER, "RESERVATION_NOT_FOUND", "reservation-not-found"),
        DELIVER_BEFORE_THE_DISPATCH(DELIVER, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        DELIVER_OF_A_REJECTED_RESERVATION(DELIVER, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        DELIVER_OF_A_RELEASED_RESERVATION(DELIVER, "INVALID_RESERVATION_STATE", "invalid-reservation-state"),
        DELIVER_WITH_A_UNIT_THAT_DID_NOT_LEAVE(DELIVER, "UNIT_NOT_ELIGIBLE", "invalid-unit-transition");

        final String command;
        final String reason;
        final String code;

        Violation(String command, String reason, String code) {
            this.command = command;
            this.reason = reason;
            this.code = code;
        }
    }

    @Autowired AmqpAdmin admin;
    @Autowired ReservationService reservations;

    @BeforeEach
    void emptyTheDeadLetterQueue() {
        admin.purgeQueue(COMMANDS_DLQ, false);
    }

    // --- the state each cell starts from ----------------------------------------------------------------------------

    private UUID stored(String status, int quantity) {
        return reservation(status, BloodType.O_POS, Component.RBC, quantity, NOW.plus(Duration.ofMinutes(30)));
    }

    /** A unit held by the reservation, written straight to the table: some of these states no command can reach. */
    private void held(UUID reservation, UnitStatus status, Instant expiresAt) {
        jdbc.sql("INSERT INTO blood_unit (id, donation_id, donor_id, blood_type, component, collected_at, "
                        + "expires_at, status, bank_id, reservation_id) VALUES (?, ?, ?, 'O_POS', 'RBC', ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                        expiresAt.minus(Duration.ofDays(400)).atOffset(ZoneOffset.UTC),
                        expiresAt.atOffset(ZoneOffset.UTC), status.name(), BANK, reservation)
                .update();
    }

    /** @return the reservation the command of the cell names */
    private UUID arrange(Violation violation) {
        UUID reservation;
        switch (violation) {
            case RESERVE_AFTER_ITS_RELEASE -> {
                reservation = UUID.randomUUID();
                // There is stock to take: the refusal is not a lack of units.
                available(BloodType.O_POS, Component.RBC, BANK, 9);
                reservations.release(reservation);
            }
            case RELEASE_AFTER_THE_DISPATCH -> {
                reservation = stored("DISPATCHED", 1);
                held(reservation, UnitStatus.IN_TRANSIT, GOOD_EXPIRY);
            }
            case RELEASE_AFTER_THE_DELIVERY -> {
                reservation = stored("DELIVERED", 1);
                held(reservation, UnitStatus.DELIVERED, GOOD_EXPIRY);
            }
            case RELEASE_WITH_A_UNIT_THAT_IS_NOT_RESERVED, DISPATCH_WITH_A_UNIT_THAT_IS_NOT_RESERVED -> {
                reservation = stored("CONFIRMED", 2);
                held(reservation, UnitStatus.RESERVED, GOOD_EXPIRY);
                held(reservation, UnitStatus.IN_TRANSIT, GOOD_EXPIRY);
            }
            case DISPATCH_OF_AN_UNKNOWN_RESERVATION, DELIVER_OF_AN_UNKNOWN_RESERVATION ->
                    reservation = UUID.randomUUID();
            case DISPATCH_OF_A_REJECTED_RESERVATION, DELIVER_OF_A_REJECTED_RESERVATION ->
                    reservation = stored("REJECTED", 1);
            case DISPATCH_OF_A_RELEASED_RESERVATION, DELIVER_OF_A_RELEASED_RESERVATION ->
                    reservation = stored("RELEASED", 1);
            case DISPATCH_WITH_FEWER_UNITS_THAN_RESERVED -> {
                reservation = stored("CONFIRMED", 2);
                held(reservation, UnitStatus.RESERVED, GOOD_EXPIRY);
            }
            case DISPATCH_WITH_AN_EXPIRED_UNIT -> {
                reservation = stored("CONFIRMED", 2);
                held(reservation, UnitStatus.RESERVED, GOOD_EXPIRY);
                held(reservation, UnitStatus.RESERVED, NOW.minusSeconds(1));
            }
            case DELIVER_BEFORE_THE_DISPATCH -> {
                reservation = stored("CONFIRMED", 1);
                held(reservation, UnitStatus.RESERVED, GOOD_EXPIRY);
            }
            case DELIVER_WITH_A_UNIT_THAT_DID_NOT_LEAVE -> {
                reservation = stored("DISPATCHED", 2);
                held(reservation, UnitStatus.IN_TRANSIT, GOOD_EXPIRY);
                held(reservation, UnitStatus.RESERVED, GOOD_EXPIRY);
            }
            default -> throw new IllegalArgumentException(violation.name());
        }
        return reservation;
    }

    // --- messages ---------------------------------------------------------------------------------------------------

    private static Envelope command(String routingKey, UUID reservation) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("reservationId", reservation.toString());
        if (RESERVE.equals(routingKey)) {
            payload.put("requestId", UUID.randomUUID().toString());
            payload.put("bloodType", "O_POS");
            payload.put("component", "RBC");
            payload.put("quantity", 1);
        }
        return envelope(routingKey, reservation.toString(), 0, "ms-distribution", payload);
    }

    /** Sent on one channel, so the broker keeps the order: the queue has a single active consumer. */
    private void publishInOrder(Envelope... envelopes) {
        rabbit.invoke(operations -> {
            for (Envelope envelope : envelopes) {
                MessageProperties props = new MessageProperties();
                props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                props.setMessageId(envelope.eventId().toString());
                operations.send(COMMANDS, envelope.eventType(), new Message(codec.write(envelope), props));
            }
            return null;
        });
    }

    private long deadLettered() {
        var info = admin.getQueueInfo(COMMANDS_DLQ);
        return info == null ? 0 : info.getMessageCount();
    }

    /** The command left the queue one way or the other, so a wrong outcome fails at once instead of timing out. */
    private void awaitSettled(Envelope command) {
        await().atMost(PATIENCE).until(() -> inboxRows(command.eventId()) > 0 || deadLettered() > 0);
    }

    private List<JsonNode> rejectionsOf(UUID reservation) {
        return outbox(REJECTED).stream()
                .filter(e -> e.get("reservationId").asString().equals(reservation.toString())).toList();
    }

    /** Everything a command could have changed. */
    private List<Map<String, Object>> state() {
        List<Map<String, Object>> rows = new ArrayList<>(jdbc.sql(
                "SELECT id, status, reservation_id, version FROM blood_unit ORDER BY id").query().listOfRows());
        rows.addAll(jdbc.sql("SELECT id, status, version FROM reservation ORDER BY id").query().listOfRows());
        rows.addAll(jdbc.sql("SELECT unit_id, to_status FROM unit_status_history ORDER BY id").query().listOfRows());
        return rows;
    }

    // --- the matrix -------------------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @EnumSource(Violation.class)
    void everyRuleACommandBreaksIsAnsweredOnceWithItsCodeAndChangesNothing(Violation violation) {
        UUID reservation = arrange(violation);
        String storedRequest = jdbc.sql("SELECT request_id::text FROM reservation WHERE id = ?").param(reservation)
                .query(String.class).optional().orElse(null);
        List<Map<String, Object>> before = state();
        Envelope command = command(violation.command, reservation);

        publish(COMMANDS, command);
        awaitSettled(command);

        assertThat(deadLettered()).as("a business refusal is answered, not dead-lettered").isZero();
        List<JsonNode> rejections = rejectionsOf(reservation);
        assertThat(rejections).hasSize(1);
        JsonNode rejection = rejections.getFirst();
        assertThat(rejection.get("commandType").asString()).isEqualTo(violation.command);
        assertThat(rejection.get("reason").asString()).isEqualTo(violation.reason);
        assertThat(rejection.get("code").asString()).isEqualTo(violation.code);
        // The saga finds its request: the one of the command for a reserve, else the one stored with the reservation.
        String expectedRequest = RESERVE.equals(violation.command)
                ? command.payload().get("requestId").asString() : storedRequest;
        if (expectedRequest == null) {
            assertThat(rejection.hasNonNull("requestId")).isFalse();
        } else {
            assertThat(rejection.get("requestId").asString()).isEqualTo(expectedRequest);
        }
        assertThat(state()).as("nothing changed").isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single())
                .as("the rejection is the only event").isEqualTo(1);

        // The broker delivers the same message again (same eventId), twice. A later command on the same channel
        // proves both copies were consumed before it: the inbox dropped them and the saga got no second answer.
        Envelope marker = command(DISPATCH, UUID.randomUUID());
        publishInOrder(command, command, marker);
        awaitSettled(marker);

        assertThat(rejectionsOf(reservation)).as("one answer per eventId").hasSize(1);
        assertThat(outboxCount(REJECTED)).as("the first answer and the one of the marker").isEqualTo(2);
        assertThat(inboxRows(command.eventId())).isEqualTo(1);
        assertThat(state()).isEqualTo(before);
        assertThat(deadLettered()).isZero();
    }
}
