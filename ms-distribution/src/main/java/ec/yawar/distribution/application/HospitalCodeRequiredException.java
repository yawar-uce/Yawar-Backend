package ec.yawar.distribution.application;

/** Logistics registers a request on behalf of a hospital and did not say which one. */
public class HospitalCodeRequiredException extends RuntimeException {

    public HospitalCodeRequiredException() {
        super("logistics must name the hospital of the request");
    }
}
