package ec.yawar.distribution.domain;

/** The request cannot go to that status from its current one. Nothing changed. */
public class InvalidRequestTransitionException extends RuntimeException {

    public static final String ERROR_CODE = "invalid-request-transition";

    private final RequestStatus from;
    private final RequestStatus to;

    public InvalidRequestTransitionException(RequestStatus from, RequestStatus to) {
        super("a request cannot go from " + from + " to " + to);
        this.from = from;
        this.to = to;
    }

    public RequestStatus from() {
        return from;
    }

    public RequestStatus to() {
        return to;
    }
}
