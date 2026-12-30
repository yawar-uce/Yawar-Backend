package ec.yawar.analytics.domain.indicators;

/** The two dates do not make a period that can be answered. */
public class InvalidPeriodException extends RuntimeException {

    public enum Reason {
        /** The last date is before the first. */
        INVERTED,
        /** More days than {@link Period#MAX_DAYS}. */
        TOO_LONG
    }

    private final Reason reason;

    public InvalidPeriodException(Reason reason) {
        super("invalid period: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
