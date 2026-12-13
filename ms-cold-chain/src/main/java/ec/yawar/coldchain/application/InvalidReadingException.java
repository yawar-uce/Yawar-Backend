package ec.yawar.coldchain.application;

/**
 * A reading or record that can never be processed (malformed payload, implausible value, a key that is not a fridge
 * id): the ingestor acknowledges and drops it, the processor skips it, nothing is retried. The code is a short fixed
 * word for metrics and logs; the message never contains the payload.
 */
public class InvalidReadingException extends RuntimeException {

    public static final String MALFORMED = "MALFORMED_PAYLOAD";
    public static final String BAD_KEY = "BAD_KEY";

    private final String code;

    public InvalidReadingException(String code, String message) {
        super(message);
        this.code = code;
    }

    public InvalidReadingException(String message) {
        this(BAD_KEY, message);
    }

    public String code() {
        return code;
    }
}
