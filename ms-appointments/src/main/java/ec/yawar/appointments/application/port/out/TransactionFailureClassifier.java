package ec.yawar.appointments.application.port.out;

/**
 * Tells what a failed database transaction means, so the application layer can decide (retry, report busy) without
 * knowing the driver or SQLSTATE codes. Implemented by the persistence adapter.
 */
public interface TransactionFailureClassifier {

    enum Kind {
        /** Serialization failure or deadlock: nothing was committed and the whole transaction may be run again. */
        RETRYABLE,
        /** A lock could not be taken within lock_timeout: the system is busy, the caller may try again later. */
        LOCK_TIMEOUT,
        /** Anything else: not handled here. */
        OTHER
    }

    /** Looks at the failure and its causes. */
    Kind classify(Throwable failure);
}
