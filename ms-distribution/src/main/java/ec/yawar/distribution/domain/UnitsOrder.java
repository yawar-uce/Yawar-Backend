package ec.yawar.distribution.domain;

import java.util.Objects;

/** What a hospital asks for. All the units are reserved or none. */
public record UnitsOrder(BloodType bloodType, Component component, int quantity, Priority priority) {

    /** The most units ms-inventory reserves in one command. */
    public static final int MAX_QUANTITY = 50;

    public UnitsOrder {
        Objects.requireNonNull(bloodType, "bloodType");
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(priority, "priority");
        if (quantity < 1 || quantity > MAX_QUANTITY) {
            throw new IllegalArgumentException("quantity is between 1 and " + MAX_QUANTITY);
        }
    }
}
