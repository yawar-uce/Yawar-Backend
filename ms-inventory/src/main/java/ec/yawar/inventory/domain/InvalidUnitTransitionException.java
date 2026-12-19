package ec.yawar.inventory.domain;

/** The unit cannot go from its state to the requested one (the table of {@link UnitStatus}). Nothing changed. */
public class InvalidUnitTransitionException extends RuntimeException {

    public static final String ERROR_CODE = "invalid-unit-transition";

    private final UnitStatus from;
    private final UnitStatus to;

    public InvalidUnitTransitionException(UnitStatus from, UnitStatus to) {
        super("a unit cannot go from " + from + " to " + to);
        this.from = from;
        this.to = to;
    }

    public UnitStatus from() {
        return from;
    }

    public UnitStatus to() {
        return to;
    }
}
