package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.distribution.application.InventoryAnswers;
import ec.yawar.distribution.domain.ReservedUnit;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The events with which ms-inventory answers the saga ({@code docs/asyncapi/ms-distribution.yaml}). Idempotent twice
 * over: the inbox of the platform drops a redelivered {@code eventId}, and an answer that is no longer expected
 * changes nothing. A payload that breaks its contract goes to the dead-letter queue at once.
 */
@Component
class InventoryEventsConsumer extends BaseConsumer {

    static final String QUEUE = "distribution.inventory-events";
    static final String UNITS_RESERVED = "inventory.units.reserved";
    static final String RESERVATION_REJECTED = "inventory.reservation.rejected";
    static final String DISPATCH_CONFIRMED = "inventory.dispatch.confirmed";
    static final String UNITS_DELIVERED = "inventory.units.delivered";

    private final InventoryAnswers answers;

    InventoryEventsConsumer(ConsumerSupport support, InventoryAnswers answers) {
        super(support);
        this.answers = answers;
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
            case UNITS_RESERVED -> answers.unitsReserved(reservationId,
                    payload.objects("units").stream().map(InventoryEventsConsumer::unit).toList(),
                    payload.instant("expiresAt"));
            case RESERVATION_REJECTED -> answers.stockRejected(reservationId);
            case DISPATCH_CONFIRMED -> answers.dispatchConfirmed(reservationId);
            case UNITS_DELIVERED -> answers.unitsDelivered(reservationId);
            default -> throw new NonRetryableMessageException("unexpected event type on " + QUEUE);
        }
    }

    private static ReservedUnit unit(Payloads unit) {
        return new ReservedUnit(unit.uuid("unitId"), unit.uuid("bankId"), unit.instant("expiresAt"));
    }
}
