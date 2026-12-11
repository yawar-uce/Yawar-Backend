package ec.yawar.coldchain.application;

/** A record that can never be processed (for example a key that is not a fridge id): skipped, not retried. */
public class InvalidReadingException extends RuntimeException {

    public InvalidReadingException(String message) {
        super(message);
    }
}
