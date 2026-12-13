package ec.yawar.coldchain.application;

/** The ways a fridge operation can be refused; each has a code of the API. */
public final class FridgeErrors {

    private FridgeErrors() {
    }

    /** No fridge has that id. */
    public static class FridgeNotFoundException extends RuntimeException {
        public FridgeNotFoundException() {
            super("fridge not found");
        }
    }

    /** The period or the filter asked for in the excursion history is not allowed: a problem of the request. */
    public static class InvalidExcursionsQueryException extends RuntimeException {
        private final String field;

        public InvalidExcursionsQueryException(String field) {
            super("invalid excursions query: " + field);
            this.field = field;
        }

        public String field() {
            return field;
        }
    }

    /** Another fridge of the same location already has that label. */
    public static class DuplicateFridgeException extends RuntimeException {
        public DuplicateFridgeException() {
            super("duplicate fridge label in the location");
        }
    }

    /** The Idempotency-Key was used for a different fridge. */
    public static class IdempotencyKeyReusedException extends RuntimeException {
        public IdempotencyKeyReusedException() {
            super("idempotency key reused for another fridge");
        }
    }
}
