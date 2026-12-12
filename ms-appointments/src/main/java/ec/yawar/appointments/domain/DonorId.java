package ec.yawar.appointments.domain;

import java.util.Objects;
import java.util.UUID;

/** Pseudonymous identifier of a donor, as assigned by ms-donors. Never a name, email or national id. */
public record DonorId(UUID value) {

    public DonorId {
        Objects.requireNonNull(value, "donor id");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
