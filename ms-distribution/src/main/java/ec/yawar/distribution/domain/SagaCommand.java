package ec.yawar.distribution.domain;

import java.util.Objects;
import java.util.UUID;

/** A command of the saga for ms-inventory, about one reservation. */
public record SagaCommand(Type type, UUID reservationId) {

    /** The commands and their routing keys on {@code yawar.commands} (the {@code commandType} of a refusal). */
    public enum Type {
        RESERVE("inventory.reserve"),
        RELEASE("inventory.release"),
        DISPATCH("inventory.dispatch"),
        DELIVER("inventory.deliver");

        private final String routingKey;

        Type(String routingKey) {
            this.routingKey = routingKey;
        }

        public String routingKey() {
            return routingKey;
        }
    }

    public SagaCommand {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(reservationId, "reservationId");
    }
}
