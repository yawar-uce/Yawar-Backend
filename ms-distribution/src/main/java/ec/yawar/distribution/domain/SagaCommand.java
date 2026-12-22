package ec.yawar.distribution.domain;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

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

        public static Optional<Type> ofRoutingKey(String routingKey) {
            return Stream.of(values()).filter(type -> type.routingKey.equals(routingKey)).findFirst();
        }
    }

    public SagaCommand {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(reservationId, "reservationId");
    }
}
