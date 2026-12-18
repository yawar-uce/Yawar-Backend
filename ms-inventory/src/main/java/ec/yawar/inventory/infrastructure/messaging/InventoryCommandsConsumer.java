package ec.yawar.inventory.infrastructure.messaging;

import ec.yawar.inventory.application.ReservationService;
import ec.yawar.inventory.application.ReservationService.ReservationNotFoundException;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.InvalidUnitTransitionException;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.InvalidReservationStateException;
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
 * <p>A command that breaks a business rule (a dispatch of a released reservation, a delivery that was never
 * dispatched, an unknown reservation) can never succeed: it goes to the dead-letter queue at once and nothing changes.
 * "Not enough stock" is not such an error: it is the normal {@code inventory.reservation.rejected} answer.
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
        try {
            switch (envelope.eventType()) {
                case RESERVE -> {
                    Reservation result = reservations.reserve(reserveRequest(reservationId, payload));
                    log.info("Command {}: reservation {} is {}", envelope.eventId(), reservationId, result.status());
                }
                case RELEASE -> reservations.release(reservationId);
                case DISPATCH -> reservations.confirmDispatch(reservationId);
                case DELIVER -> reservations.confirmDelivery(reservationId);
                default -> throw new NonRetryableMessageException("unexpected command on " + QUEUE);
            }
        } catch (InvalidReservationStateException | ReservationNotFoundException | InvalidUnitTransitionException
                | UnitRuleException e) {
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
