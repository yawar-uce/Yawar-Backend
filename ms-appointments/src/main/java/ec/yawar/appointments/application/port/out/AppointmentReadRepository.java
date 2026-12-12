package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.application.AppointmentView;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.PointId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read side of the donor's own appointments (join with the point, one query, no N+1). Every method filters on the
 * donor, so another donor's appointment is indistinguishable from a missing one (T01). Plain reads, no locks.
 */
public interface AppointmentReadRepository {

    /**
     * The donor's appointments, newest slot first (start descending, then id), {@code limit} rows from {@code offset}.
     */
    List<AppointmentView> findByDonor(DonorId donorId, int limit, long offset);

    /** One appointment of the donor; empty when it does not exist or belongs to someone else. */
    Optional<AppointmentView> findByIdAndDonor(AppointmentId id, DonorId donorId);

    /**
     * One row of the staff intake list: the appointment as stored (the start time is the appointment's own column,
     * so it is answerable even when the slot row of a point edit or close is gone), the donor's eligibility
     * projection ({@code null} when no row has arrived yet), the donation when one was recorded, and today's local
     * date by the database clock, the same one intake uses, and the date of the latest donation of the donor recorded
     * by this service ({@code null} when none), read in the same query. Identifiers only: no name, no contact data.
     */
    record IntakeRow(AppointmentId id, DonorId donorId, Instant startsAt, AppointmentStatus status,
            Eligibility eligibility, UUID donationId, LocalDate today, LocalDate lastDonationDate) {
    }

    /** Today's local date (America/Guayaquil) by the database clock, the one intake and the NO_SHOW job use. */
    LocalDate databaseToday();

    /**
     * The non-cancelled appointments of a point on a local date, by start time then id, {@code limit} rows from
     * {@code offset}. One query joining the eligibility projection and the donation (no N+1), served by
     * {@code idx_appointment_point_date}.
     */
    List<IntakeRow> findIntakeRows(PointId pointId, LocalDate date, int limit, long offset);
}
