package ec.yawar.appointments.domain;

/** Lifecycle of an appointment. Only BOOKED can be cancelled or rescheduled. */
public enum AppointmentStatus {
    BOOKED,
    CANCELLED,
    /** The donation was recorded at intake (YAW-240). */
    COMPLETED,
    /** The donor did not come. */
    NO_SHOW
}
