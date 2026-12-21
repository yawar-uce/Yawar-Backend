package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.distribution.application.port.out.SagaCommands;
import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.SagaCommand;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@link SagaCommands} on the transactional outbox of yawar-platform: the row is written in the transaction of the
 * caller and the relay publishes it to {@code yawar.commands} after commit. The payload records below are the contract
 * of ms-inventory ({@code docs/asyncapi/ms-inventory.yaml}). Neither the hospital nor any person travels in them.
 */
@Component
class OutboxSagaCommands implements SagaCommands {

    private static final String RESERVATION = "reservation";

    private final Outbox outbox;

    OutboxSagaCommands(Outbox outbox) {
        this.outbox = outbox;
    }

    /** Payload of {@code inventory.reserve}; {@code bankId} is left out, units of any bank will do. */
    public record ReserveUnits(UUID reservationId, UUID requestId, BloodType bloodType,
            ec.yawar.distribution.domain.Component component, int quantity) {
    }

    /** Payload of {@code inventory.release}, {@code inventory.dispatch} and {@code inventory.deliver}. */
    public record ReservationCommand(UUID reservationId) {
    }

    @Override
    public UUID send(DistributionRequest request, SagaCommand command) {
        Object payload = command.type() == SagaCommand.Type.RESERVE
                ? new ReserveUnits(command.reservationId(), request.id(), request.order().bloodType(),
                        request.order().component(), request.order().quantity())
                : new ReservationCommand(command.reservationId());
        // The version the request gets when this transaction stores it.
        return outbox.append(OutboxMessage.command(command.type().routingKey(), RESERVATION,
                command.reservationId().toString(), request.version() + 1, payload));
    }
}
