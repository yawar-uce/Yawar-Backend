package ec.yawar.analytics.application.ingest;

/** The history cannot be written now. Trying again later is the right thing to do. */
public class StoreUnavailableException extends RuntimeException {

    public StoreUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
