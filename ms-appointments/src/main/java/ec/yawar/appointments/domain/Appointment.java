package ec.yawar.appointments.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import lombok.Getter;

/**
 * A donor's reservation of one place in one slot. {@code date} is the local date (America/Guayaquil) of the slot, the
 * day RN-02 counts. {@code version} is set by persistence (If-Match / ETag) and is not touched here.
 *
 * <p>The aggregate only knows its own transitions. Whether the slot still has a place is decided by the database
 * (conditional UPDATE of the slot, ADR-048), and whether the donor has another active appointment by the partial
 * unique indexes, so neither is checked in memory. {@code slotId} is null only when the slot row of a CANCELLED
 * appointment was deleted outside the service (an edit or a close keeps the slots that appointments reference); the
 * point and start time stay on the appointment.
 */
@Getter
public class Appointment {

    private final AppointmentId id;
    private final DonorId donorId;
    private SlotId slotId;
    private PointId pointId;
    private Instant startsAt;
    private LocalDate date;
    private AppointmentStatus status;
    private CancelReason cancelReason;
    private final long version;

    private Appointment(AppointmentId id, DonorId donorId, SlotId slotId, PointId pointId, Instant startsAt,
            AppointmentStatus status, CancelReason cancelReason, long version) {
        this.id = Objects.requireNonNull(id, "id");
        this.donorId = Objects.requireNonNull(donorId, "donorId");
        this.pointId = Objects.requireNonNull(pointId, "pointId");
        this.startsAt = Objects.requireNonNull(startsAt, "startsAt");
        this.status = Objects.requireNonNull(status, "status");
        this.slotId = slotId;
        if (status == AppointmentStatus.BOOKED && slotId == null) {
            throw new IllegalArgumentException("a BOOKED appointment needs a slot");
        }
        if ((status == AppointmentStatus.CANCELLED) != (cancelReason != null)) {
            throw new IllegalArgumentException("a cancel reason is set if and only if the appointment is CANCELLED");
        }
        this.cancelReason = cancelReason;
        this.date = localDateOf(startsAt);
        this.version = version;
    }

    /** A new BOOKED appointment of the donor in the slot. */
    public static Appointment book(DonorId donorId, Slot slot) {
        Objects.requireNonNull(slot, "slot");
        return new Appointment(AppointmentId.newId(), donorId, slot.id(), slot.pointId(), slot.startsAt(),
                AppointmentStatus.BOOKED, null, 0);
    }

    /** Rebuilds a stored appointment; the same consistency rules apply. */
    public static Appointment restore(AppointmentId id, DonorId donorId, SlotId slotId, PointId pointId,
            Instant startsAt, AppointmentStatus status, CancelReason cancelReason, long version) {
        return new Appointment(id, donorId, slotId, pointId, startsAt, status, cancelReason, version);
    }

    /** The local date (America/Guayaquil) a slot starting at the instant falls on. */
    public static LocalDate localDateOf(Instant startsAt) {
        return startsAt.atZone(DonationPoint.ZONE).toLocalDate();
    }

    /** Ownership check helper (T01): only the donor who booked may cancel or reschedule. */
    public boolean belongsTo(DonorId donor) {
        return donorId.equals(donor);
    }

    public void requireOwner(DonorId donor) {
        if (!belongsTo(donor)) {
            throw new NotOwnerException(id);
        }
    }

    /**
     * Cancels a BOOKED appointment, keeping its slot reference.
     *
     * <p>A slot that has already started cannot be cancelled: from that moment the appointment is a no-show or a
     * donation, not something the donor can undo, so cancelling must not be a way to dodge NO_SHOW. Marking past
     * BOOKED appointments as NO_SHOW is not done here; it belongs to the intake task (YAW-240).
     *
     * @param now the current instant of the database clock, compared with the start of the slot
     * @return true when the state changed, so the caller gives the place back exactly once; false when it was already
     *         CANCELLED (idempotent, the first reason stays, even if the slot has started since)
     * @throws AppointmentNotBookableStateException when COMPLETED or NO_SHOW
     * @throws SlotInPastException when BOOKED and the slot has started (422 slot-in-the-past)
     * @throws IllegalArgumentException for RESCHEDULED, which is not a stored reason (see {@link CancelReason})
     */
    public boolean cancel(CancelReason reason, Instant now) {
        Objects.requireNonNull(reason, "reason");
        if (reason == CancelReason.RESCHEDULED) {
            throw new IllegalArgumentException("RESCHEDULED is not a cancellation of the appointment");
        }
        if (status == AppointmentStatus.CANCELLED) {
            return false;
        }
        requireBooked();
        requireNotStarted(now);
        status = AppointmentStatus.CANCELLED;
        cancelReason = reason;
        return true;
    }

    /**
     * Moves a BOOKED appointment to another slot, keeping its id. Like {@link #cancel}, it is refused once the
     * current slot has started. Whether the target has started is decided by the database when its place is taken.
     *
     * @param now the current instant of the database clock, compared with the start of the current slot
     * @return the slot that was left, which the caller must release; empty when the target is the current slot
     *         (nothing changes)
     * @throws AppointmentNotBookableStateException when not BOOKED
     * @throws SlotInPastException when the current slot has started (422 slot-in-the-past)
     */
    public Optional<SlotId> reschedule(Slot target, Instant now) {
        Objects.requireNonNull(target, "target");
        requireBooked();
        requireNotStarted(now);
        if (target.id().equals(slotId)) {
            return Optional.empty();
        }
        SlotId left = slotId;
        slotId = target.id();
        pointId = target.pointId();
        startsAt = target.startsAt();
        date = localDateOf(target.startsAt());
        return Optional.of(left);
    }

    /** @throws SlotInPastException when the slot of this BOOKED appointment started at or before {@code now} */
    public void requireNotStarted(Instant now) {
        Objects.requireNonNull(now, "now");
        if (!now.isBefore(startsAt)) {
            throw new SlotInPastException(slotId);
        }
    }

    /**
     * Whether intake may record the donation of this appointment on {@code today}: it must be BOOKED and dated today.
     * The state is checked first (a COMPLETED appointment already has its donation, a CANCELLED or NO_SHOW one never
     * can), then the date.
     *
     * @param today the local date (America/Guayaquil) of the database clock
     * @throws Donation.IntakeRefusedException ALREADY_RECORDED when COMPLETED, NOT_TODAY when dated another day
     * @throws AppointmentNotBookableStateException when CANCELLED or NO_SHOW (409 appointment-not-bookable-state)
     */
    public void requireRecordable(LocalDate today) {
        Objects.requireNonNull(today, "today");
        switch (status) {
            case COMPLETED -> throw new Donation.IntakeRefusedException(Donation.Refusal.ALREADY_RECORDED);
            case CANCELLED, NO_SHOW -> throw new AppointmentNotBookableStateException(id, status);
            case BOOKED -> { }
        }
        if (!date.equals(today)) {
            throw new Donation.IntakeRefusedException(Donation.Refusal.NOT_TODAY);
        }
    }

    /**
     * BOOKED to COMPLETED at intake, on the day of the appointment. The slot reference stays and the slot counter is
     * not touched: the place was taken when booking and stays taken by a donor who came.
     *
     * @throws Donation.IntakeRefusedException, AppointmentNotBookableStateException as {@link #requireRecordable}
     */
    public void recordDonation(LocalDate today) {
        requireRecordable(today);
        status = AppointmentStatus.COMPLETED;
    }

    public boolean isBooked() {
        return status == AppointmentStatus.BOOKED;
    }

    private void requireBooked() {
        if (status != AppointmentStatus.BOOKED) {
            throw new AppointmentNotBookableStateException(id, status);
        }
    }
}
