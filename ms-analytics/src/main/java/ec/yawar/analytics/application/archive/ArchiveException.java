package ec.yawar.analytics.application.archive;

/** A month could not be archived or restored. */
public class ArchiveException extends RuntimeException {

    public enum Reason {
        /** Only a month that has ended is archived. */
        MONTH_NOT_OVER,
        /** There is no file of that month. */
        NOT_ARCHIVED,
        /** The folder or the bucket could not be read or written. */
        STORE_FAILED
    }

    private final Reason reason;

    public ArchiveException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
