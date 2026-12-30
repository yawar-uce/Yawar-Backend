package ec.yawar.analytics.application.ingest;

/** The history refuses what it was given: the data is wrong, and trying again changes nothing. */
public class StoreRejectedException extends RuntimeException {

    public StoreRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
