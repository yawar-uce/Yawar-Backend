package ec.yawar.coldchain.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A refrigerator (or any cold-chain component) with its sensor, which is 1:1 with it (ADR-049): the id of the fridge is
 * the id of the sensor in every reading. The location is a donation point or a hospital of another service, so it is
 * only an id.
 *
 * @param id         fridge and sensor id
 * @param label      what people call it ("Plasma 2, blood bank"): it travels in alerts, so it holds no personal data
 * @param locationId donation point or hospital that holds it
 * @param component  what it keeps
 * @param range      acceptable temperatures
 * @param demo       true for a fridge of a demonstration: its sensor is the simulator, and its excursions say so
 */
public record Fridge(UUID id, String label, UUID locationId, Component component, TemperatureRange range,
        boolean demo) {

    public static final int MAX_LABEL = 80;

    public Fridge {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(locationId, "locationId");
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(range, "range");
        label = label == null ? "" : label.strip();
        if (label.isEmpty() || label.length() > MAX_LABEL) {
            throw new InvalidFridgeException("the label must have 1 to " + MAX_LABEL + " characters");
        }
        if (label.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidFridgeException("the label cannot contain control characters");
        }
    }

    /** A real fridge. */
    public Fridge(UUID id, String label, UUID locationId, Component component, TemperatureRange range) {
        this(id, label, locationId, component, range, false);
    }

    /** A new real fridge; without a range it takes the one of its component. */
    public static Fridge register(String label, UUID locationId, Component component, Double min, Double max) {
        return register(label, locationId, component, min, max, false);
    }

    /** A new fridge, real or of a demonstration; without a range it takes the one of its component. */
    public static Fridge register(String label, UUID locationId, Component component, Double min, Double max,
            boolean demo) {
        Objects.requireNonNull(component, "component");
        if ((min == null) != (max == null)) {
            throw new InvalidFridgeException("give both ends of the range or none");
        }
        TemperatureRange range = min == null ? component.defaultRange() : TemperatureRange.of(min, max);
        return new Fridge(UUID.randomUUID(), label, locationId, component, range, demo);
    }

    public boolean sameDefinitionAs(Fridge other) {
        return label.equalsIgnoreCase(other.label) && locationId.equals(other.locationId)
                && component == other.component && range.equals(other.range) && demo == other.demo;
    }
}
