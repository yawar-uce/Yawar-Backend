package ec.yawar.distribution.application;

/** No request has that id, or it belongs to another hospital: the caller cannot tell which. */
public class RequestNotFoundException extends RuntimeException {

    public static final String ERROR_CODE = "request-not-found";

    public RequestNotFoundException() {
        super(ERROR_CODE);
    }
}
