package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.distribution.application.InventoryAnswers;
import ec.yawar.distribution.domain.RejectionCode;
import ec.yawar.distribution.domain.ReservedUnit;
import ec.yawar.distribution.domain.SagaCommand;
import ec.yawar.distribution.domain.StatusReason;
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
    static final String COMMAND_REJECTED = "inventory.command.rejected";
    static final String RESERVATION_RELEASED = "inventory.reservation.released";
    static final String UNIT_BLOCKED = "inventory.unit.blocked";
    static final String UNIT_DISCARDED = "inventory.unit.discarded";

    /** Why ms-inventory released a reservation; part of its contract. */
    enum ReleaseReason { REQUESTED, EXPIRED, UNIT_BLOCKED }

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
        switch (envelope.eventType()) {
            case UNIT_BLOCKED -> unitLost(payload, StatusReason.UNIT_BLOCKED);
            case UNIT_DISCARDED -> unitLost(payload, StatusReason.UNIT_DISCARDED);
            default -> reservationEvent(envelope.eventType(), payload.uuid("reservationId"), payload);
        }
    }

    /** Most units that are blocked or discarded were in no reservation. */
    private void unitLost(Payloads payload, StatusReason reason) {
        UUID reservationId = payload.optionalUuid("reservationId");
        if (reservationId != null) {
            answers.unitLost(reservationId, reason);
        }
    }

    private void reservationEvent(String type, UUID reservationId, Payloads payload) {
        switch (type) {
            case UNITS_RESERVED -> answers.unitsReserved(reservationId,
                    payload.objects("units").stream().map(InventoryEventsConsumer::unit).toList(),
                    payload.instant("expiresAt"));
            case RESERVATION_REJECTED -> answers.stockRejected(reservationId);
            case DISPATCH_CONFIRMED -> answers.dispatchConfirmed(reservationId);
            case UNITS_DELIVERED -> answers.unitsDelivered(reservationId);
            case RESERVATION_RELEASED -> {
                switch (payload.enumValue("reason", ReleaseReason.class)) {
                    case REQUESTED -> { }   // the answer to our own release
                    case EXPIRED -> answers.reservationReleased(reservationId, StatusReason.RESERVATION_EXPIRED);
                    case UNIT_BLOCKED -> answers.reservationReleased(reservationId, StatusReason.UNIT_BLOCKED);
                }
            }
            case COMMAND_REJECTED -> answers.commandRefused(
                    SagaCommand.Type.ofRoutingKey(payload.text("commandType"))
                            .orElseThrow(() -> payload.invalid("commandType is not a command of the saga")),
                    reservationId,
                    RejectionCode.of(payload.text("code"))
                            .orElseThrow(() -> payload.invalid("code has no compensation")));
            default -> throw new NonRetryableMessageException("unexpected event type on " + QUEUE);
        }
    }

    private static ReservedUnit unit(Payloads unit) {
        return new ReservedUnit(unit.uuid("unitId"), unit.uuid("bankId"), unit.instant("expiresAt"));
    }
}
