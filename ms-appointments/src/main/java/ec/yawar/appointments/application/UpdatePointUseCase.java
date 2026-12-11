package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotGenerator;
import ec.yawar.appointments.domain.SlotId;
import java.time.Clock;
import java.util.List;
import java.util.function.LongPredicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Edits a point, or closes it ({@code close = true}, the PUT with status CLOSED), and regenerates its slots in the
 * same transaction (ADR-048, "Editing a point"): missing future slots are inserted, free ones follow the new
 * capacity, free ones the schedule no longer produces are deleted; slots with bookings stay as they are. A slot with
 * bookings that the schedule no longer produces is marked retired: its appointments are honoured, but nobody new can
 * book or reschedule into it and it is not listed (and the mark is cleared if a later edit produces it again).
 *
 * <p>The version the caller read must be the current one (If-Match); the database checks it again on save. A closed
 * point cannot be edited, and closing it again changes nothing (idempotent, whatever the version sent). An edit
 * that leaves the validity end of a drive in the past is refused (invalid-point); closing such a drive is allowed.
 *
 * <p><b>Not yet:</b> closing must also cancel the future BOOKED appointments with reason POINT_CLOSED and publish
 * the cancellations (RN-04). Appointments do not exist until YAW-239, which adds that step here, in this
 * transaction. Until then a closed point only stops being offered and loses its free slots.
 */
@Service
public class UpdatePointUseCase {

    private final DonationPointRepository points;
    private final SlotRepository slots;
    private final SlotGenerator generator;
    private final FreeSlotWindow window;
    private final Clock clock;
    private final int horizonDays;

    public UpdatePointUseCase(DonationPointRepository points, SlotRepository slots, SlotGenerator generator,
            FreeSlotWindow window, Clock clock, @Value("${yawar.appointments.slots.horizon-days:14}") int horizonDays) {
        this.points = points;
        this.slots = slots;
        this.generator = generator;
        this.window = window;
        this.clock = clock;
        this.horizonDays = horizonDays;
    }

    @Transactional
    public PointView execute(PointId id, LongPredicate expectedVersion, PointData data, boolean close) {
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
        // A closed point generates nothing, so every free future slot goes; the booked ones are kept (YAW-239).
        List<Slot> generated = generator.generate(saved, horizonDays);
        slots.upsertFreeFuture(generated);
        List<SlotId> produced = generated.stream().map(Slot::id).toList();
        slots.deleteFreeFutureNotIn(id, clock.instant(), produced);
        slots.syncRetiredFuture(id, clock.instant(), produced);
        return window.view(saved);
    }
}
