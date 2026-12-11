package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.AppointmentEvents.Placement;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.AppointmentRepository.DuplicateIdempotencyKeyException;
import ec.yawar.appointments.application.port.out.AppointmentRepository.StaleAppointmentVersionException;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier.Kind;
import ec.yawar.appointments.domain.AlreadyBookedException;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentNotBookableStateException;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.DonorNotReadyException;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.EligibilitySpecification;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotFullException;
import ec.yawar.appointments.domain.SlotId;
import ec.yawar.appointments.domain.SlotInPastException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Book, cancel and reschedule an appointment (HU-03, ADR-048). Each operation is one short database transaction with
 * no network call; the database arbitrates every race (conditional UPDATE of the slot, unique indexes, row locks).
 *
 * <p>Every attempt runs in a fresh transaction ({@code REQUIRES_NEW}), also when the caller already has one: a retry
 * after a deadlock or serialization failure must start from a clean transaction, and a failed attempt must not
 * poison an outer one.
 *
 * <p>Lock order everywhere: appointment row, then point rows (share), then slot rows in id order. A transaction that
 * fails with a retryable failure (serialization failure, deadlock) is run again from the start, at most
 * {@value #MAX_ATTEMPTS} attempts in total with a short random pause, and counted in
 * {@code yawar.appointments.tx.retries}. A lock that is not available within the lock timeout ends the operation
 * with {@link BusyTryAgainException} (nothing changed; the API answers 503 with Retry-After); so does a retryable
 * failure that is still there after the last attempt.
 *
 * <p>Callers are identified by the Keycloak subject; the donor is found through the local eligibility projection
 * (never by asking ms-donors). An unknown caller gets {@link DonorNotReadyException} when booking, and "not found"
 * when cancelling or rescheduling, exactly as for another donor's appointment (T01: no way to tell them apart).
 *
 * <p>Appointments whose slot has already started cannot be cancelled or rescheduled. "Started" is decided by the
 * database clock only ({@link SlotReservation#databaseNow}, one read per transaction), the same clock the
 * conditional UPDATE of the slot uses; the service {@link Clock} is used for local dates (eligibility). Marking such
 * BOOKED appointments as NO_SHOW is done by the intake task (YAW-240), not here.
 *
 * <p>Every real change publishes its event through {@link AppointmentEvents} (transactional outbox) in the same
 * transaction: booked, cancelled, or for a reschedule cancelled(RESCHEDULED) and booked (no order between the two,
 * same aggregate version). A replay of a booking, a repeated cancel and a reschedule to the current slot change
 * nothing and publish nothing; a rolled back attempt (a retry, a lost race) publishes nothing either, because its
 * outbox rows roll back with it.
 *
 * <p><b>Do not call this service inside another transaction.</b> Each attempt is {@code REQUIRES_NEW}, so a caller
 * that holds a transaction would hold two pool connections at once (and could exhaust the pool under load). Callers
 * run it outside any transaction and do their other writes afterwards.
 */
@Service
public class BookingService {

    static final int MAX_ATTEMPTS = 3;

    private final TransactionOperations tx;
    private final EligibilityRepository eligibilities;
    private final AppointmentRepository appointments;
    private final SlotRepository slots;
    private final SlotReservation reservation;
    private final AppointmentEvents events;
    private final TransactionFailureClassifier failures;
    private final Clock clock;
    private final EligibilitySpecification eligibilityRule = new EligibilitySpecification();
    private final Counter retries;

    @Autowired
    public BookingService(PlatformTransactionManager transactionManager, EligibilityRepository eligibilities,
            AppointmentRepository appointments, SlotRepository slots, SlotReservation reservation,
            AppointmentEvents events, TransactionFailureClassifier failures, Clock clock, MeterRegistry meters) {
        this(requiresNew(transactionManager), eligibilities, appointments, slots, reservation, events, failures,
                clock, meters);
    }

    /** For tests that replace the transaction handling. */
    BookingService(TransactionOperations tx, EligibilityRepository eligibilities, AppointmentRepository appointments,
            SlotRepository slots, SlotReservation reservation, AppointmentEvents events,
            TransactionFailureClassifier failures, Clock clock, MeterRegistry meters) {
        this.tx = tx;
        this.eligibilities = eligibilities;
        this.appointments = appointments;
        this.slots = slots;
        this.reservation = reservation;
        this.events = events;
        this.failures = failures;
        this.clock = clock;
        this.retries = Counter.builder("yawar.appointments.tx.retries")
                .description("Booking transactions repeated after a serialization failure or a deadlock")
                .register(meters);
    }

    private static TransactionOperations requiresNew(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * Books one place of the slot for the caller.
     *
     * <p><b>Idempotency-Key.</b> The key is unique per donor. Repeating a request (same key, same slot) returns the
     * stored appointment and takes nothing more; the same key for another slot is refused with
     * {@link IdempotencyKeyReusedException}. The transaction starts with an advisory lock on (donor, key), before
     * the lookup and before any place is taken: a repeat that arrives while the first request is still running
     * waits there, then finds the stored appointment, even when the first request took the last place. The unique
     * index stays the arbiter behind it: should two attempts still race (for example the first one was written
     * outside this service), the loser rolls back, giving its place back, and returns the stored appointment.
     *
     * @throws DonorNotReadyException no eligibility row yet (409)
     * @throws ec.yawar.appointments.domain.NotEligibleException the donor may not donate that day (422, with the date
     *         when one is known)
     * @throws SlotNotFoundException when the slot does not exist (404)
     * @throws SlotFullException when no place is left, or the slot was retired by a point edit (409)
     * @throws PointClosedException when the point is closed (422)
     * @throws SlotInPastException when the slot has started (422)
     * @throws IdempotencyKeyReusedException the key was used for a booking of another slot (422)
     * @throws ec.yawar.appointments.domain.AlreadyBookedException the donor already has an active appointment or one
     *         that day (RN-02); the place taken a moment earlier is given back by the rollback
     * @throws BusyTryAgainException a lock was not available in time (503)
     */
    public Appointment book(String userId, SlotId slotId, String idempotencyKey) {
        try {
            return inTransaction(() -> doBook(userId, slotId, idempotencyKey));
        } catch (DuplicateIdempotencyKeyException | AlreadyBookedException lostRace) {
            // Another transaction with the same key committed first; our attempt (and its place) was rolled back.
            // The database may report that race either as the duplicate key or, when the other row got in between
            // the key check and the day index, as RN-02: so whenever the key now has a stored appointment, this
            // request is a repeat of it. Without one, the failure is genuine and is passed on unchanged.
            DonorId donor = eligibilities.findByUserId(userId).map(Eligibility::donorId)
                    .orElseThrow(DonorNotReadyException::new);
            Appointment stored = appointments.findByIdempotencyKey(donor, idempotencyKey)
                    .orElseThrow(() -> lostRace);
            return sameRequest(stored, slotId);
        }
    }

    /**
     * Cancels the caller's appointment and frees its place; cancelling twice has the effect of cancelling once.
     *
     * @throws AppointmentNotFoundException when there is no such appointment of the caller (also for another donor's)
     * @throws SlotInPastException when the slot has started (422)
     * @throws AppointmentNotBookableStateException when COMPLETED or NO_SHOW
     */
    public Appointment cancel(String userId, AppointmentId id) {
        return inTransaction(() -> {
            Appointment appointment = lockOwned(userId, id);
            if (appointment.isBooked()) {
                // Appointment, then point (share), then slot: a cancel racing a point edit waits for it (or the other
                // way round), so the edit never sees a place that is about to be released.
                reservation.lockInOrder(List.of(appointment.getSlotId()));
            }
            if (!appointment.cancel(CancelReason.DONOR, reservation.databaseNow())) {
                return appointment;
            }
            releaseOrFail(appointment.getSlotId());
            Appointment cancelled = appointments.update(appointment);
            events.cancelled(cancelled);
            return cancelled;
        });
    }

    /**
     * Moves the caller's appointment to another slot in one transaction: the old place is freed and the new one is
     * taken, or nothing changes. The eligibility is checked again for the new date. A retired slot offers no place, so
     * a move into it is refused with {@link SlotFullException}, like a full slot.
     *
     * @param expectedVersion the version the client read (If-Match)
     * @throws AppointmentNotFoundException when there is no such appointment of the caller (also for another donor's)
     * @throws StaleAppointmentVersionException when it is not the stored one (412)
     * @throws AppointmentNotBookableStateException when the appointment is not BOOKED
     * @throws SlotInPastException when the current slot, or the target, has started (422)
     */
    public Appointment reschedule(String userId, AppointmentId id, SlotId targetSlot, long expectedVersion) {
        return inTransaction(() -> {
            Appointment appointment = lockOwned(userId, id);
            if (appointment.getVersion() != expectedVersion) {
                throw new StaleAppointmentVersionException(id);
            }
            if (!appointment.isBooked()) {
                throw new AppointmentNotBookableStateException(id, appointment.getStatus());
            }
            Instant now = reservation.databaseNow();
            appointment.requireNotStarted(now);
            Slot target = slots.findById(targetSlot).orElseThrow(() -> new SlotNotFoundException(targetSlot));
            if (target.id().equals(appointment.getSlotId())) {
                return appointment;
            }
            Eligibility eligibility = eligibilities.findByDonorId(appointment.getDonorId())
                    .orElseThrow(DonorNotReadyException::new);
            eligibilityRule.requireSatisfiedBy(eligibility, Appointment.localDateOf(target.startsAt()),
                    Appointment.localDateOf(clock.instant()));
            // Both slots (and their points) are locked in a fixed order before any of them changes.
            reservation.lockInOrder(List.of(appointment.getSlotId(), target.id()));
            Placement before = Placement.of(appointment);
            Optional<SlotId> left = appointment.reschedule(target, now);
            take(target);
            releaseOrFail(left.orElseThrow());
            Appointment moved = appointments.update(appointment);
            events.rescheduled(before, moved);
            return moved;
        });
    }

    private Appointment doBook(String userId, SlotId slotId, String idempotencyKey) {
        Eligibility eligibility = eligibilities.findByUserId(userId).orElseThrow(DonorNotReadyException::new);
        // First thing, before the lookup and before any place is taken: a parallel repeat waits here for the first
        // request to commit and then finds its appointment (it would otherwise find the slot full).
        appointments.lockIdempotencyKey(eligibility.donorId(), idempotencyKey);
        Optional<Appointment> replay = appointments.findByIdempotencyKey(eligibility.donorId(), idempotencyKey);
        if (replay.isPresent()) {
            return sameRequest(replay.get(), slotId);
        }
        Slot slot = slots.findById(slotId).orElseThrow(() -> new SlotNotFoundException(slotId));
        eligibilityRule.requireSatisfiedBy(eligibility, Appointment.localDateOf(slot.startsAt()),
                Appointment.localDateOf(clock.instant()));
        take(slot);
        Appointment appointment = Appointment.book(eligibility.donorId(), slot);
        // A unique violation here (RN-02) leaves the transaction unusable; it rolls back, giving the place back.
        appointments.insert(appointment, idempotencyKey);
        events.booked(appointment);
        return appointment;
    }

    /** The stored appointment of a repeated key, when the repeat names the same slot; otherwise the key was reused. */
    private static Appointment sameRequest(Appointment stored, SlotId requested) {
        if (!requested.equals(stored.getSlotId())) {
            throw new IdempotencyKeyReusedException();
        }
        return stored;
    }

    private void take(Slot slot) {
        switch (reservation.reserve(slot.id())) {
            case RESERVED -> { }
            case SLOT_FULL -> throw new SlotFullException(slot.id());
            case SLOT_IN_PAST -> throw new SlotInPastException(slot.id());
            case SLOT_NOT_FOUND -> throw new SlotNotFoundException(slot.id());
            case POINT_CLOSED -> throw new PointClosedException(slot.pointId());
        }
    }

    private void releaseOrFail(SlotId slotId) {
        if (!reservation.release(slotId)) {
            // booked is already 0 although a BOOKED appointment points at the slot: never hide it, roll back.
            throw new IllegalStateException("slot " + slotId + " has no place to give back");
        }
    }

    /**
     * The caller's appointment, row-locked. The lookup filters on the caller's donor id, so an appointment of another
     * donor, an unknown id and an unknown caller all end in the same "not found", and nobody else's row is locked.
     */
    private Appointment lockOwned(String userId, AppointmentId id) {
        DonorId donor = eligibilities.findByUserId(userId).map(Eligibility::donorId)
                .orElseThrow(() -> new AppointmentNotFoundException(id));
        return appointments.findOwnedForUpdate(id, donor).orElseThrow(() -> new AppointmentNotFoundException(id));
    }

    private <T> T inTransaction(Supplier<T> work) {
        for (int attempt = 1;; attempt++) {
            try {
                return tx.execute(status -> work.get());
            } catch (RuntimeException e) {
                Kind kind = failures.classify(e);
                if (kind == Kind.LOCK_TIMEOUT) {
                    throw new BusyTryAgainException(e);
                }
                if (kind != Kind.RETRYABLE) {
                    throw e;
                }
                if (attempt >= MAX_ATTEMPTS) {
                    // Still deadlocking or failing to serialize after the last attempt: nothing changed, so the
                    // caller may repeat the request (503 with Retry-After), exactly as for a lock timeout.
                    throw new BusyTryAgainException(e);
                }
                retries.increment();
                pause(attempt);
            }
        }
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(5, 25) * attempt);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while retrying a transaction", ie);
        }
    }
}
