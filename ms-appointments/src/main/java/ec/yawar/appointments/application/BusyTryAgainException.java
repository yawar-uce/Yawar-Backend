package ec.yawar.appointments.application;

/**
 * A lock needed by the operation was not available within the lock timeout (SQLSTATE 55P03; 2 s in production), or
 * a deadlock or serialization failure repeated until the bounded retries ran out. Nothing was changed. The REST layer answers 503 busy-try-again with a {@code Retry-After} header; the caller may
 * repeat the same request.
 */
public class BusyTryAgainException extends RuntimeException {

    public static final String ERROR_CODE = "busy-try-again";

    public BusyTryAgainException(Throwable cause) {
        super("the resource is busy, try again shortly", cause);
    }

    public String code() {
        return ERROR_CODE;
    }
}
