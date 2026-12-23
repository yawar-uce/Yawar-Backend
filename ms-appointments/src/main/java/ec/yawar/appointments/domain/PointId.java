package ec.yawar.appointments.domain;

import java.util.Objects;
import java.util.UUID;

/** Identifier of a donation point. */
public record PointId(UUID value) {

    public PointId {
        Objects.requireNonNull(value, "point id");
    }

    public static PointId newId() {
        return new PointId(UUID.randomUUID());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
