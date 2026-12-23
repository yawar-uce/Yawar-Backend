package ec.yawar.appointments.application;

/**
 * The date asked for by the intake list is more than one day from today (database clock, America/Guayaquil). It is a
 * request parameter out of its range, answered as 400 {@code invalid-request} with the field {@code date}, like a
 * missing or malformed date. The message carries no request data.
 */
public class IntakeDateOutOfRangeException extends RuntimeException {

    public IntakeDateOutOfRangeException() {
        super("date must be today, the day before or the day after");
    }
}
