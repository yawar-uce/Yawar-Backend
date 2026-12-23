package ec.yawar.appointments.domain;

/** All places of the slot are taken (409 slot-full). */
public class SlotFullException extends RuntimeException {

    public SlotFullException(SlotId slotId) {
        super("slot " + slotId + " is full");
    }
}
