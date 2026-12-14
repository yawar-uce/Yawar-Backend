package ec.yawar.appointments.domain;

/** The slot has already started, so it cannot be booked (422 slot-in-the-past). */
public class SlotInPastException extends RuntimeException {

    public static final String ERROR_CODE = "slot-in-the-past";

    public SlotInPastException(SlotId slotId) {
        super("slot " + slotId + " has already started");
    }

    public String code() {
        return ERROR_CODE;
    }
}
