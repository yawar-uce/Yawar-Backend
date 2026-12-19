package ec.yawar.distribution.application;

/** Logistics named a hospital that is not registered. */
public class UnknownHospitalException extends RuntimeException {

    public static final String ERROR_CODE = "unknown-hospital";

    public UnknownHospitalException() {
        super("the hospital is not registered");
    }
}
