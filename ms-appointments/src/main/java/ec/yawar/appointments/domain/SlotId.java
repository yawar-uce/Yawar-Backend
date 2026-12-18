package ec.yawar.appointments.domain;

import java.util.Objects;
import java.util.UUID;

/** Identifier of a slot. */
public record SlotId(UUID value) {

    public SlotId {
        Objects.requireNonNull(value, "slot id");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
