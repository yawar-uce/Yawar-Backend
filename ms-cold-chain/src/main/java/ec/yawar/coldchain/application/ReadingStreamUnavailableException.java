package ec.yawar.coldchain.application;

/** The reading stream did not acknowledge in time: the caller must not acknowledge the sensor message. */
public class ReadingStreamUnavailableException extends RuntimeException {

    public ReadingStreamUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
