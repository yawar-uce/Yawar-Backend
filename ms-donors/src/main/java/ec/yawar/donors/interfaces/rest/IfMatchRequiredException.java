package ec.yawar.donors.interfaces.rest;

/** A conditional request came without {@code If-Match}: 428 with the code {@code if-match-required}. */
class IfMatchRequiredException extends RuntimeException {

    IfMatchRequiredException() {
        super("If-Match is required");
    }
}
