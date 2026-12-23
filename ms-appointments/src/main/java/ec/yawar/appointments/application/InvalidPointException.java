package ec.yawar.appointments.application;

/** The point data breaks a domain rule (422 invalid-point). The reason is a fixed rule text, never user input. */
public class InvalidPointException extends RuntimeException {

    public InvalidPointException(String reason) {
        super(reason);
    }
}
