package ec.yawar.appointments.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AppointmentTest {

    // 2090-03-05T02:30Z is 2090-03-04 21:30 in Guayaquil (UTC-5): the local date differs from the UTC date.
    private static final Instant LATE_EVENING = Instant.parse("2090-03-05T02:30:00Z");
    private static final Instant NEXT_MORNING = Instant.parse("2090-03-05T14:00:00Z");
    private static final Instant NOW = Instant.parse("2090-03-01T10:00:00Z");

    private final DonorId donor = new DonorId(UUID.randomUUID());
    private final PointId point = PointId.newId();

    private Slot slot(Instant startsAt, int capacity) {
        return Slot.open(new SlotId(UUID.randomUUID()), point, startsAt, capacity);
    }

    // Sc1: booking a free slot gives the appointment and decreases the free places of the slot.
    @Test
    void bookingAFreeSlotGivesABookedAppointmentAndOnePlaceLess() {
        Slot slot = slot(NEXT_MORNING, 2);

        Appointment appointment = Appointment.book(donor, slot);

        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(appointment.getSlotId()).isEqualTo(slot.id());
        assertThat(appointment.getPointId()).isEqualTo(point);
        assertThat(appointment.getDonorId()).isEqualTo(donor);
        assertThat(appointment.getCancelReason()).isNull();
        assertThat(appointment.getVersion()).isZero();
        assertThat(slot.book().free()).isEqualTo(slot.free() - 1);
    }

    @Test
    void theDateIsTheLocalDateInGuayaquilNotTheUtcDate() {
        Appointment appointment = Appointment.book(donor, slot(LATE_EVENING, 1));

        assertThat(appointment.getDate()).isEqualTo(LocalDate.of(2090, 3, 4));
    }

    // Sc2 at domain level: the last place can be taken once; the in-memory slot refuses the second one. The real
    // arbitration under concurrency is the conditional UPDATE, covered by the integration tests.
    @Test
    void theLastPlaceCanBeTakenOnlyOnce() {
        Slot lastPlace = slot(NEXT_MORNING, 1).book();

        assertThat(lastPlace.isFull()).isTrue();
        assertThatThrownBy(lastPlace::book).isInstanceOf(SlotFullException.class);
    }

    // Sc4: cancelling frees the place.
    @Test
    void cancelChangesStateOnceAndKeepsTheFirstReason() {
        Appointment appointment = Appointment.book(donor, slot(NEXT_MORNING, 1));

        assertThat(appointment.cancel(CancelReason.DONOR, NOW)).isTrue();
        assertThat(appointment.cancel(CancelReason.POINT_CLOSED, NOW)).isFalse(); // idempotent: nothing to release again

        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(appointment.getCancelReason()).isEqualTo(CancelReason.DONOR);
        assertThat(appointment.getSlotId()).isNotNull();
    }

    @Test
    void cancelledAppointmentFreesThePlaceInTheSlot() {
        Slot taken = slot(NEXT_MORNING, 1).book();

        assertThat(taken.release().free()).isEqualTo(1);
    }

    @Test
    void reschedulingIsNotAStoredCancellation() {
        Appointment appointment = Appointment.book(donor, slot(NEXT_MORNING, 1));

        assertThatThrownBy(() -> appointment.cancel(CancelReason.RESCHEDULED, NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyABookedAppointmentCanBeCancelled() {
        Slot slot = slot(NEXT_MORNING, 1);
        for (AppointmentStatus status : new AppointmentStatus[] {AppointmentStatus.COMPLETED,
                AppointmentStatus.NO_SHOW}) {
            Appointment finished = Appointment.restore(AppointmentId.newId(), donor, slot.id(), point,
                    slot.startsAt(), status, null, 3);

            assertThatThrownBy(() -> finished.cancel(CancelReason.DONOR, NOW))
                    .isInstanceOf(AppointmentNotBookableStateException.class)
                    .satisfies(e -> assertThat(((AppointmentNotBookableStateException) e).code())
                            .isEqualTo("appointment-not-bookable-state"));
        }
    }

    // Sc4: rescheduling frees the old slot (returned to the caller) and takes the new one.
    @Test
    void rescheduleMovesTheAppointmentAndReturnsTheSlotToRelease() {
        Slot first = slot(NEXT_MORNING, 1);
        Slot second = slot(NEXT_MORNING.plusSeconds(86400), 1);
        Appointment appointment = Appointment.book(donor, first);

        Optional<SlotId> left = appointment.reschedule(second, NOW);

        assertThat(left).contains(first.id());
        assertThat(appointment.getSlotId()).isEqualTo(second.id());
        assertThat(appointment.getStartsAt()).isEqualTo(second.startsAt());
        assertThat(appointment.getDate()).isEqualTo(LocalDate.of(2090, 3, 6));
        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.BOOKED);
    }

    @Test
    void reschedulingToTheSameSlotChangesNothing() {
        Slot slot = slot(NEXT_MORNING, 1);
        Appointment appointment = Appointment.book(donor, slot);

        assertThat(appointment.reschedule(slot, NOW)).isEmpty();
        assertThat(appointment.getSlotId()).isEqualTo(slot.id());
    }

    @Test
    void aCancelledAppointmentCannotBeRescheduled() {
        Appointment appointment = Appointment.book(donor, slot(NEXT_MORNING, 1));
        appointment.cancel(CancelReason.DONOR, NOW);

        assertThatThrownBy(() -> appointment.reschedule(slot(NEXT_MORNING.plusSeconds(3600), 1), NOW))
                .isInstanceOf(AppointmentNotBookableStateException.class);
    }

    // A slot that has started is a no-show or a donation, never something to undo: cancelling must not dodge NO_SHOW.
    @Test
    void cancelOnceTheSlotHasStartedIsRejectedAndChangesNothing() {
        Appointment appointment = Appointment.book(donor, slot(NEXT_MORNING, 1));

        for (Instant now : new Instant[] {NEXT_MORNING, NEXT_MORNING.plusSeconds(1), NEXT_MORNING.plusSeconds(86400)}) {
            assertThatThrownBy(() -> appointment.cancel(CancelReason.DONOR, now))
                    .isInstanceOf(SlotInPastException.class)
                    .satisfies(e -> assertThat(((SlotInPastException) e).code()).isEqualTo("slot-in-the-past"));
        }
        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(appointment.getCancelReason()).isNull();
        // One second before the start it is still allowed.
        assertThat(appointment.cancel(CancelReason.DONOR, NEXT_MORNING.minusSeconds(1))).isTrue();
    }

    @Test
    void cancellingAnAlreadyCancelledAppointmentStaysIdempotentEvenAfterTheSlotStarted() {
        Appointment appointment = Appointment.book(donor, slot(NEXT_MORNING, 1));
        appointment.cancel(CancelReason.DONOR, NOW);

        assertThat(appointment.cancel(CancelReason.DONOR, NEXT_MORNING.plusSeconds(60))).isFalse();
    }

    @Test
    void rescheduleOnceTheCurrentSlotHasStartedIsRejectedAndChangesNothing() {
        Slot first = slot(NEXT_MORNING, 1);
        Appointment appointment = Appointment.book(donor, first);
        Slot later = slot(NEXT_MORNING.plusSeconds(86400), 1);

        assertThatThrownBy(() -> appointment.reschedule(later, NEXT_MORNING))
                .isInstanceOf(SlotInPastException.class);
        assertThatThrownBy(() -> appointment.reschedule(first, NEXT_MORNING.plusSeconds(5)))
                .isInstanceOf(SlotInPastException.class);

        assertThat(appointment.getSlotId()).isEqualTo(first.id());
        assertThat(appointment.getStartsAt()).isEqualTo(first.startsAt());
    }

    @Test
    void ownershipIsCheckedAgainstTheDonor() {
        Appointment appointment = Appointment.book(donor, slot(NEXT_MORNING, 1));
        DonorId other = new DonorId(UUID.randomUUID());

        assertThat(appointment.belongsTo(donor)).isTrue();
        assertThat(appointment.belongsTo(other)).isFalse();
        appointment.requireOwner(donor);
        assertThatThrownBy(() -> appointment.requireOwner(other)).isInstanceOf(NotOwnerException.class)
                .satisfies(e -> assertThat(((NotOwnerException) e).code()).isEqualTo("not-owner"));
    }

    @Test
    void restoreRejectsInconsistentState() {
        Slot slot = slot(NEXT_MORNING, 1);

        assertThatThrownBy(() -> Appointment.restore(AppointmentId.newId(), donor, null, point, slot.startsAt(),
                AppointmentStatus.BOOKED, null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Appointment.restore(AppointmentId.newId(), donor, slot.id(), point, slot.startsAt(),
                AppointmentStatus.BOOKED, CancelReason.DONOR, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Appointment.restore(AppointmentId.newId(), donor, slot.id(), point, slot.startsAt(),
                AppointmentStatus.CANCELLED, null, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCancelledAppointmentMayLoseItsSlotReference() {
        Appointment restored = Appointment.restore(AppointmentId.newId(), donor, null, point, NEXT_MORNING,
                AppointmentStatus.CANCELLED, CancelReason.POINT_CLOSED, 2);

        assertThat(restored.getSlotId()).isNull();
        assertThat(restored.getDate()).isEqualTo(LocalDate.of(2090, 3, 5));
    }
}
