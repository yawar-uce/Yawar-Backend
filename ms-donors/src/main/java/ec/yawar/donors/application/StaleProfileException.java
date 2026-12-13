package ec.yawar.donors.application;

/** The profile changed since the version the caller edited: it must be read again (optimistic locking). */
public class StaleProfileException extends RuntimeException {
}
