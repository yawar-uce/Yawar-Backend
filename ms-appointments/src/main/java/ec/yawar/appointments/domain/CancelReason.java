package ec.yawar.appointments.domain;

/**
 * Why a place was given back. DONOR and POINT_CLOSED are stored on a CANCELLED appointment. RESCHEDULED never
 * leaves an appointment CANCELLED (a reschedule moves the same appointment to another slot): it is the reason of
 * the cancellation fact published for the slot that was freed.
 */
public enum CancelReason {
    DONOR,
    POINT_CLOSED,
    RESCHEDULED
}
