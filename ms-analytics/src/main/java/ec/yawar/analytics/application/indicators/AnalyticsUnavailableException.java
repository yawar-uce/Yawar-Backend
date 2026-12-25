package ec.yawar.analytics.application.indicators;

/** The analytical database does not answer now: nothing can be said, and the caller must try again later. */
public class AnalyticsUnavailableException extends RuntimeException {

    public AnalyticsUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
