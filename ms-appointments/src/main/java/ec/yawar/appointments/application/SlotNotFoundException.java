package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.SlotId;

/** No such slot (404 slot-not-found). */
public class SlotNotFoundException extends RuntimeException {

    public static final String ERROR_CODE = "slot-not-found";

    public SlotNotFoundException(SlotId id) {
        super("slot " + id + " not found");
    }

    public String code() {
        return ERROR_CODE;
    }
}
