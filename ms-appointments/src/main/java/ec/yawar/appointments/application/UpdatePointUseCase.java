package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotGenerator;
import ec.yawar.appointments.domain.SlotId;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.function.LongPredicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Edits a point, or closes it ({@code close = true}, the PUT with status CLOSED), and regenerates its slots in the
 * same transaction (ADR-048, "Editing a point"): missing future slots are inserted, free ones follow the new
 * capacity, free ones the schedule no longer produces are deleted; slots with bookings stay as they are. A slot with
 * bookings that the new schedule no longer produces is marked retired: its appointments are honoured, but nobody new
 * can book or reschedule into it and it is not listed (and the mark is cleared if a later edit produces it again).
 *
 * <p>The version the caller read must be the current one (If-Match); the database checks it again on save. A closed
 * point cannot be edited, and closing it again changes nothing (idempotent, whatever the version sent, and no event
 * is published again). An edit that leaves the validity end of a drive in the past is refused (invalid-point);
 * closing such a drive is allowed.
 *
 * <p><b>Closing cancels the future appointments (RN-04, HU-10).</b> In the same transaction as the close, every
 * BOOKED appointment of the point whose slot has not started is cancelled with reason {@code POINT_CLOSED}, its place
 * is counted back (nothing becomes bookable: the point is closed), and one {@code appointments.appointment.cancelled}
 * event per appointment goes to the outbox. A booking that races the close either committed before it (the point is
 * read {@code FOR SHARE} by the booking, so the close waits for it, and then sees and cancels the appointment) or
 * starts after it and is refused with point-closed: no future BOOKED appointment is left on a closed point. The free
 * future slots are deleted afterwards, except those an appointment still references, cancelled ones included: they
 * keep the {@code slotId} of that appointment and of its event, belong to a CLOSED point and are never offered.
 *
 * <p><b>Lock order and retry.</b> The close locks the point first (its UPDATE) and the appointments after it; cancel
 * and reschedule lock the appointment first and then the point (share). A deadlock between them is therefore
 * possible, and the whole use case runs with the same bounded retry as booking ({@link RetryingTransaction}: at most
 * 3 attempts, each in a fresh transaction, then 503 busy-try-again). It must not be called inside another
 * transaction, and this class does not call {@link BookingService}: that would hold two pool connections at once.
 */
@Service
public class UpdatePointUseCase {

    private final DonationPointRepository points;
    private final SlotRepository slots;
    private final SlotGenerator generator;
    private final FreeSlotWindow window;
    private final Clock clock;
    private final int horizonDays;
    private final AppointmentRepository appointments;
    private final SlotReservation reservation;
    private final AppointmentEvents events;
    private final RetryingTransaction retrying;
    private final TransactionOperations plain;

    @Autowired
    public UpdatePointUseCase(DonationPointRepository points, SlotRepository slots, SlotGenerator generator,
            FreeSlotWindow window, Clock clock, @Value("${yawar.appointments.slots.horizon-days:14}") int horizonDays,
            AppointmentRepository appointments, SlotReservation reservation, AppointmentEvents events,
            PlatformTransactionManager transactionManager, TransactionFailureClassifier failures,
            MeterRegistry meters) {
        this(points, slots, generator, window, clock, horizonDays, appointments, reservation, events,
                RetryingTransaction.requiresNew(transactionManager), new TransactionTemplate(transactionManager),
                failures, meters);
    }

    /** For tests that replace the transaction handling. */
    UpdatePointUseCase(DonationPointRepository points, SlotRepository slots, SlotGenerator generator,
            FreeSlotWindow window, Clock clock, int horizonDays, AppointmentRepository appointments,
            SlotReservation reservation, AppointmentEvents events, TransactionOperations tx,
            TransactionOperations plainTx, TransactionFailureClassifier failures, MeterRegistry meters) {
        this.plain = plainTx;
        this.points = points;
        this.slots = slots;
        this.generator = generator;
        this.window = window;
        this.clock = clock;
        this.horizonDays = horizonDays;
        this.appointments = appointments;
        this.reservation = reservation;
        this.events = events;
        this.retrying = new RetryingTransaction(tx, failures, meters);
    }

    /**
     * An ordinary edit is one plain transaction, as before (a lock held by another transaction ends in the
     * concurrent-change answer of the API). A close runs with the bounded retry, because it takes its locks in the
     * opposite order to cancel and reschedule.
     *
     * <p>Two closes started together with the same version: the loser fails the version check of the save because the
     * winner just committed; it is run once more, finds the point closed and answers like any repeated close. It is
     * run again only when the point is now CLOSED: a plainly wrong If-Match answers 412 at once.
     *
     * @throws BusyTryAgainException (close only) a lock was not available in time, or the retries ran out (503);
     *         nothing changed
     */
    public PointView execute(PointId id, LongPredicate expectedVersion, PointData data, boolean close) {
        if (!close) {
            return plain.execute(status -> apply(id, expectedVersion, data, false));
        }
        try {
            return retrying.run(() -> apply(id, expectedVersion, data, true));
        } catch (StalePointVersionException stale) {
            boolean closedMeanwhile = retrying.run(
                    () -> points.findById(id).map(DonationPoint::isClosed).orElse(false));
            if (!closedMeanwhile) {
                throw stale;
            }
            return retrying.run(() -> apply(id, expectedVersion, data, true));
        }
    }

    private PointView apply(PointId id, LongPredicate expectedVersion, PointData data, boolean close) {
        DonationPoint point = points.findById(id).orElseThrow(() -> new PointNotFoundException(id));
        if (point.isClosed()) {
            if (close) {
                return window.view(point);
            }
            throw new PointClosedException(id);
        }
        if (!expectedVersion.test(point.getVersion())) {
            throw new StalePointVersionException(id);
        }
        try {
            point.update(data.name(), data.address(), data.location(), data.validFrom(), data.validTo(),
                    data.domainSchedules());
        } catch (IllegalArgumentException e) {
            throw new InvalidPointException(e.getMessage());
        }
        if (close) {
            // Closing an already expired drive must stay possible, so its dates are not checked then.
            point.close();
        } else {
            data.requireNotExpired(clock);
        }
        DonationPoint saved = points.save(point);
        if (close) {
            // After the point row is updated (and locked): every booking that committed earlier is visible here, and
            // none can commit later because the point is closed.
            cancelFutureAppointments(id);
        }
        // A closed point generates nothing, so every free future slot goes, now including the ones just emptied,
        // except those an appointment references (cancelled ones too) and those with bookings.
        List<Slot> generated = generator.generate(saved, horizonDays);
        slots.upsertFreeFuture(generated);
        List<SlotId> produced = generated.stream().map(Slot::id).toList();
        slots.deleteFreeFutureNotIn(id, clock.instant(), produced);
        slots.syncRetiredFuture(id, clock.instant(), produced);
        return window.view(saved);
    }

    private void cancelFutureAppointments(PointId id) {
        List<Appointment> booked = appointments.lockFutureBookedOfPoint(id);
        if (booked.isEmpty()) {
            return;
        }
        // Slots are locked in id order, once, before any of them changes.
        reservation.lockInOrder(booked.stream().map(Appointment::getSlotId).distinct().toList());
        Instant now = reservation.databaseNow();
        for (Appointment appointment : booked) {
            appointment.cancel(CancelReason.POINT_CLOSED, now);
            if (!reservation.release(appointment.getSlotId())) {
                // booked is already 0 although a BOOKED appointment points at the slot: never hide it, roll back.
                throw new IllegalStateException("slot " + appointment.getSlotId() + " has no place to give back");
            }
            events.cancelled(appointments.update(appointment));
        }
    }
}
