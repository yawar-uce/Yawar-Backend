package ec.yawar.campaigns.application;

/**
 * Two writers met on the same data and this one lost: its transaction was rolled back and nothing of it was stored, so
 * repeating is safe.
 */
public class ConcurrentChangeException extends RuntimeException {

    public ConcurrentChangeException(Throwable cause) {
        super("the data was changing at the same time; nothing was stored", cause);
    }
}
