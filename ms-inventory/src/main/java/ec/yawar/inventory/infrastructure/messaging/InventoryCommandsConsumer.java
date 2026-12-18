package ec.yawar.inventory.infrastructure.messaging;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.application.ReservationService.SagaCommand;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.InvalidUnitTransitionException;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.UnitRuleException;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The commands of the dispatch saga of ms-distribution, on {@code yawar.commands} (README, "Event contract"):
 * {@code inventory.reserve}, {@code inventory.release}, {@code inventory.dispatch} and {@code inventory.deliver}.
 * The answers are events ({@code inventory.units.reserved}, {@code inventory.reservation.rejected}, …) written to the
 * outbox in the same transaction as the change.
 *
 * <p>The queue has a single active consumer, so the commands are handled one at a time in arrival order even with
 * several replicas (YAW-DOC-07 §7.3.3). Idempotency does not depend on that: the inbox drops a redelivered
 * {@code eventId}, and every command is idempotent by {@code reservationId} (a repeat with another id finds the stored
 * reservation).
 *
 * <p>A release, dispatch or delivery that breaks a business rule (an unknown reservation, a dispatch of a released
 * one, a delivery that was never dispatched, a unit that cannot leave) is <b>answered</b>, not dead-lettered: nothing
 * changes, {@code inventory.command.rejected} goes to the outbox in this transaction and the command is consumed, so
 * the saga compensates at once. "Not enough stock" is not such an error: it is the normal
 * {@code inventory.reservation.rejected} answer of a reserve.
 *
 * <p>The dead-letter queue is left for what no answer can fix: a payload that breaks the contract (at once) and a
 * technical failure that survives the retries.
 */
@Component
class InventoryCommandsConsumer extends BaseConsumer {

    static final String QUEUE = "inventory.commands";
    static final String RESERVE = "inventory.reserve";
    static final String RELEASE = "inventory.release";
    static final String DISPATCH = "inventory.dispatch";
    static final String DELIVER = "inventory.deliver";

    private static final Logger log = LoggerFactory.getLogger(InventoryCommandsConsumer.class);

    private final ReservationService reservations;

    InventoryCommandsConsumer(ConsumerSupport support, ReservationService reservations) {
        super(support);
        this.reservations = reservations;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payloads payload = Payloads.of(envelope);
        UUID reservationId = payload.uuid("reservationId");
        switch (envelope.eventType()) {
            case RESERVE -> reserve(envelope, reserveRequest(reservationId, payload));
            case RELEASE -> answer(envelope, SagaCommand.of(SagaCommand.Type.RELEASE, reservationId));
            case DISPATCH -> answer(envelope, SagaCommand.of(SagaCommand.Type.DISPATCH, reservationId));
            case DELIVER -> answer(envelope, SagaCommand.of(SagaCommand.Type.DELIVER, reservationId));
            default -> throw new NonRetryableMessageException("unexpected command on " + QUEUE);
        }
    }

    private void answer(Envelope envelope, SagaCommand command) {
        reservations.handle(command).ifPresent(rejection -> log.info("Command {} ({}) answered with {}: {}",
                envelope.eventId(), rejection.commandType(), OutboxInventoryEvents.COMMAND_REJECTED,
                rejection.code()));
    }

    private void reserve(Envelope envelope, ReserveRequest request) {
        try {
            Reservation result = reservations.reserve(request);
            log.info("Command {}: reservation {} is {}", envelope.eventId(), request.reservationId(),
                    result.status());
        } catch (InvalidUnitTransitionException | UnitRuleException e) {
            throw new NonRetryableMessageException(envelope.eventType() + " refused: " + e.getClass().getSimpleName());
        }
    }

    private static ReserveRequest reserveRequest(UUID reservationId, Payloads payload) {
        int quantity = payload.integer("quantity");
        if (quantity < 1 || quantity > ReserveRequest.MAX_QUANTITY) {
            throw payload.invalid("quantity is out of range");
        }
        return new ReserveRequest(reservationId, payload.uuid("requestId"), payload.optionalUuid("bankId"),
                payload.enumValue("bloodType", BloodType.class),
                payload.enumValue("component", ec.yawar.inventory.domain.Component.class), quantity);
    }
}
