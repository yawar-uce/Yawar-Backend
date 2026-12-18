package ec.yawar.appointments.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * The record of one donation, made at intake when the appointment becomes COMPLETED (YAW-240). It names the
 * appointment, the donor and the point, and when it happened; it carries no clinical data. {@code date} is the local
 * date (America/Guayaquil) of {@code donatedAt}. {@code recordedBy} is the Keycloak subject of the staff member: it
 * stays in the database for audit, and it is left out of {@link #toString()} so that it cannot reach a log.
 */
public record Donation(UUID id, AppointmentId appointmentId, DonorId donorId, PointId pointId, Instant donatedAt,
        LocalDate date, String recordedBy) {

    public Donation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(appointmentId, "appointmentId");
        Objects.requireNonNull(donorId, "donorId");
        Objects.requireNonNull(pointId, "pointId");
        Objects.requireNonNull(donatedAt, "donatedAt");
        Objects.requireNonNull(date, "date");
        if (recordedBy == null || recordedBy.isBlank()) {
            throw new IllegalArgumentException("recordedBy must not be blank");
        }
    }

    /** A new donation of the appointment's donor, at the instant given (the database clock of the transaction). */
    public static Donation record(Appointment appointment, Instant donatedAt, String recordedBy) {
        Objects.requireNonNull(appointment, "appointment");
        Objects.requireNonNull(donatedAt, "donatedAt");
        return new Donation(UUID.randomUUID(), appointment.getId(), appointment.getDonorId(), appointment.getPointId(),
                donatedAt, Appointment.localDateOf(donatedAt), recordedBy);
    }

    @Override
    public String toString() {
        return "Donation[" + id + ", appointment " + appointmentId + "]";
    }

    /** Why intake refused to record the donation of a BOOKED-or-not appointment, each with its stable problem code. */
    public enum Refusal {
        /** The appointment is COMPLETED already (409 donation-already-recorded). */
        ALREADY_RECORDED("donation-already-recorded"),
        /** The local date of the appointment is not today by the database clock (422 appointment-not-today). */
        NOT_TODAY("appointment-not-today"),
        /** The donor profile lacks mandatory fields (422 profile-incomplete, HU-03 scenario 3). */
        PROFILE_INCOMPLETE("profile-incomplete");

        private final String code;

        Refusal(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** Intake refused to record the donation for the {@link Refusal reason} given; nothing was written. */
    public static class IntakeRefusedException extends RuntimeException {

        private final Refusal refusal;

        public IntakeRefusedException(Refusal refusal) {
            super("donation not recorded: " + refusal.code());
            this.refusal = refusal;
        }

        public Refusal refusal() {
            return refusal;
        }

        public String code() {
            return refusal.code();
        }
    }
}
