package ec.yawar.distribution.application;

/** The request changed since the caller read it. Nothing was saved. */
public class StaleRequestVersionException extends RuntimeException {

    public static final String ERROR_CODE = "stale-request";

    public StaleRequestVersionException() {
        super(ERROR_CODE);
    }
}
