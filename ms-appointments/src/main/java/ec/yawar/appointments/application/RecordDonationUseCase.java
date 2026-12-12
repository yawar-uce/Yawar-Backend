package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.DonorNotReadyException;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.EligibilitySpecification;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.NotEligibleException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Records the donation of a donor who came to an appointment (HU-03, YAW-240): the appointment becomes COMPLETED, the
 * {@code donation} row is written and {@code appointments.donation.recorded} goes to the outbox, all in one short
 * transaction with no network call, run through {@link RetryingTransaction} (deadlock and serialization failures are
 * repeated from the start, a lock timeout ends in {@link BusyTryAgainException}). Staff only: the role is checked by
 * the API; the appointment is found by id whoever owns it.
 *
 * <p><b>Order inside the transaction</b>, the one the tests pin down:
 * <ol>
 *   <li>advisory transaction lock on the Idempotency-Key, so that a parallel repeat waits for the first request;</li>
 *   <li>lookup of the key: the same appointment and the same staff subject give the stored donation (a replay,
 *       nothing new is written or published); the same appointment with another staff subject gives
 *       {@code donation-already-recorded}; another appointment gives {@link IdempotencyKeyReusedException};</li>
 *   <li>{@code SELECT appointment FOR UPDATE} (404 when missing);</li>
 *   <li>state (COMPLETED: donation already recorded; CANCELLED or NO_SHOW: not bookable state), then "dated today by
 *       the database clock" ({@link Appointment#requireRecordable});</li>
 *   <li>the eligibility row (none: {@link DonorNotReadyException}), {@code profileComplete} (HU-03 Sc3), the
 *       {@link EligibilitySpecification} for today, and the local safety net: no donation of that donor recorded in
 *       this service within the minimum interval;</li>
 *   <li>the conditional UPDATE {@code status = 'COMPLETED' WHERE status = 'BOOKED'}, the donation insert and the
 *       outbox row.</li>
 * </ol>
 *
 * <p><b>Locks.</b> Idempotency-Key (advisory), then the appointment row. Intake takes no point or slot lock and does
 * not touch {@code slot.booked}: the place stays taken by a donor who came. So it is compatible with the lock order of
 * booking, cancel and reschedule (appointment, point share, slots) and of closing a point (point, then appointments):
 * it never holds a lock another operation needs while it waits for one it does not hold, and the donation insert only
 * takes key-share locks on the appointment (its own) and the point row, which a point update does not conflict with.
 * Against cancel and close the appointment row serializes: whoever commits first wins, the other sees the new state.
 * Each attempt is {@code REQUIRES_NEW}: do not call this inside another transaction (two pool connections).
 *
 * <p>"Today" is the local date (America/Guayaquil) of the database clock, read once per transaction like the booking
 * rules do for "started", so the service clock never decides it. No personal data is logged: the staff subject is
 * stored in the donation row and goes nowhere else.
 */
@Service
public class RecordDonationUseCase {

    /** The donation and the version of the appointment after it became COMPLETED (the ETag of the answer). */
    public record Recorded(Donation donation, long appointmentVersion) {
    }

    private final RetryingTransaction retrying;
    private final EligibilityRepository eligibilities;
    private final AppointmentRepository appointments;
    private final SlotReservation reservation;
    private final AppointmentEvents events;
    private final Period minInterval;
    private final EligibilitySpecification eligibilityRule = new EligibilitySpecification();

    @Autowired
    public RecordDonationUseCase(PlatformTransactionManager transactionManager, EligibilityRepository eligibilities,
            AppointmentRepository appointments, SlotReservation reservation, AppointmentEvents events,
            TransactionFailureClassifier failures, MeterRegistry meters,
            @Value("${yawar.appointments.intake.min-interval:P3M}") Period minInterval) {
        this(RetryingTransaction.requiresNew(transactionManager), eligibilities, appointments, reservation, events,
                failures, meters, minInterval);
    }

    /** For tests that replace the transaction handling. */
    RecordDonationUseCase(TransactionOperations tx, EligibilityRepository eligibilities,
            AppointmentRepository appointments, SlotReservation reservation, AppointmentEvents events,
            TransactionFailureClassifier failures, MeterRegistry meters, Period minInterval) {
        this.retrying = new RetryingTransaction(tx, failures, meters);
        this.eligibilities = eligibilities;
        this.appointments = appointments;
        this.reservation = reservation;
        this.events = events;
        this.minInterval = minInterval;
    }

    /**
     * @param staff the Keycloak subject of the staff member; kept in the donation row (audit), never published
     * @throws AppointmentNotFoundException no such appointment (404)
     * @throws ec.yawar.appointments.domain.AppointmentNotBookableStateException CANCELLED or NO_SHOW (409)
     * @throws Donation.IntakeRefusedException already recorded, also when another staff member repeats the key (409), not today (422) or profile incomplete (422)
     * @throws DonorNotReadyException no eligibility row yet (409, Retry-After)
     * @throws NotEligibleException not eligible today, or a donation within the minimum interval (422)
     * @throws IdempotencyKeyReusedException the key belongs to the donation of another appointment (422)
     * @throws BusyTryAgainException a lock was not available in time (503); nothing changed
     */
    public Recorded record(String staff, AppointmentId id, String idempotencyKey) {
        return retrying.run(() -> doRecord(staff, id, idempotencyKey));
    }

    private Recorded doRecord(String staff, AppointmentId id, String idempotencyKey) {
        appointments.lockDonationKey(idempotencyKey);
        Optional<Donation> replay = appointments.findDonationByKey(idempotencyKey);
        if (replay.isPresent()) {
            Donation stored = replay.get();
            if (!stored.appointmentId().equals(id)) {
                throw new IdempotencyKeyReusedException();
            }
            if (!stored.recordedBy().equals(staff)) {
                // A key is the retry token of one staff member: another one repeating it is a second recording
                // attempt on an appointment that is COMPLETED already, not a retry.
                throw new Donation.IntakeRefusedException(Donation.Refusal.ALREADY_RECORDED);
            }
            long version = appointments.findById(id).map(Appointment::getVersion).orElseThrow();
            return new Recorded(stored, version);
        }
        Appointment appointment = appointments.findByIdForUpdate(id)
                .orElseThrow(() -> new AppointmentNotFoundException(id));
        Instant now = reservation.databaseNow();
        LocalDate today = Appointment.localDateOf(now);
        appointment.requireRecordable(today);
        requireReadyToDonate(appointment, today);
        appointment.recordDonation(today);
        Appointment completed = appointments.complete(appointment);
        Donation donation = Donation.record(completed, now, staff);
        appointments.insertDonation(donation, idempotencyKey);
        events.donationRecorded(donation, completed.getVersion());
        return new Recorded(donation, completed.getVersion());
    }

    private void requireReadyToDonate(Appointment appointment, LocalDate today) {
        Eligibility eligibility = eligibilities.findByDonorId(appointment.getDonorId())
                .orElseThrow(DonorNotReadyException::new);
        if (!eligibility.profileComplete()) {
            throw new Donation.IntakeRefusedException(Donation.Refusal.PROFILE_INCOMPLETE);
        }
        eligibilityRule.requireSatisfiedBy(eligibility, today, today);
        // Safety net, in case the projection is stale: this service's own record of the last donation.
        appointments.lastDonationDate(appointment.getDonorId()).ifPresent(last -> {
            LocalDate next = last.plus(minInterval);
            if (today.isBefore(next)) {
                throw new NotEligibleException(next);
            }
        });
    }
}
