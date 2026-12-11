package ec.yawar.appointments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier.Kind;
import ec.yawar.appointments.domain.AlreadyBookedException;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.NotEligibleException;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import ec.yawar.appointments.domain.SlotInPastException;
import ec.yawar.appointments.infrastructure.persistence.PostgresFailureClassifier;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionOperations;

/** The retry policy and the order of steps of the booking service, with ports replaced (no database). */
class BookingServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2090-06-01T15:00:00Z"), ZoneOffset.UTC);

    private final EligibilityRepository eligibilities = mock(EligibilityRepository.class);
    private final AppointmentRepository appointments = mock(AppointmentRepository.class);
    private final SlotRepository slots = mock(SlotRepository.class);
    private final SlotReservation reservation = mock(SlotReservation.class);
    private final AppointmentEvents events = mock(AppointmentEvents.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final DonorId donor = new DonorId(UUID.randomUUID());
    private final Slot slot = Slot.open(new SlotId(UUID.randomUUID()), PointId.newId(),
            Instant.parse("2090-06-14T13:00:00Z"), 2);
    private BookingService service;

    @BeforeEach
    void setUp() {
        service = new BookingService(TransactionOperations.withoutTransaction(), eligibilities, appointments, slots,
                reservation, events, new PostgresFailureClassifier(), CLOCK, meters);
        when(eligibilities.findByUserId("u")).thenReturn(Optional.of(new Eligibility(donor, "u", true, null, true, 1)));
        when(appointments.findByIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(reservation.reserve(slot.id())).thenReturn(SlotReservation.Outcome.RESERVED);
        // The database clock, a few days before the slot starts (the service clock above is only for local dates).
        when(reservation.databaseNow()).thenReturn(Instant.parse("2090-06-10T15:00:00Z"));
    }

    private static RuntimeException deadlock() {
        return new DeadlockLoserDataAccessException("deadlock", new SQLException("deadlock detected", "40P01"));
    }

    private double retryCount() {
        return meters.counter("yawar.appointments.tx.retries").count();
    }

    @Test
    void aDeadlockIsRetriedAndTheSecondAttemptWins() {
        when(slots.findById(slot.id())).thenThrow(deadlock()).thenReturn(Optional.of(slot));

        Appointment appointment = service.book("u", slot.id(), "k");

        assertThat(appointment.getSlotId()).isEqualTo(slot.id());
        assertThat(retryCount()).isEqualTo(1.0);
        verify(appointments).insert(any(), any());
    }

    @Test
    void whenTheBoundedRetriesRunOutTheCallerGetsBusyTryAgainNotAConflict() {
        RuntimeException deadlock = deadlock();
        when(slots.findById(slot.id())).thenThrow(deadlock);

        assertThatThrownBy(() -> service.book("u", slot.id(), "k")).isInstanceOf(BusyTryAgainException.class)
                .hasCause(deadlock)
                .satisfies(e -> assertThat(((BusyTryAgainException) e).code()).isEqualTo("busy-try-again"));

        assertThat(retryCount()).isEqualTo(BookingService.MAX_ATTEMPTS - 1.0);
        verify(slots, times(BookingService.MAX_ATTEMPTS)).findById(slot.id());
    }

    @Test
    void exhaustedRetriesOfCancelAndRescheduleAreBusyTryAgainToo() {
        AppointmentId id = AppointmentId.newId();
        when(appointments.findOwnedForUpdate(id, donor)).thenThrow(deadlock());

        assertThatThrownBy(() -> service.cancel("u", id)).isInstanceOf(BusyTryAgainException.class);
        assertThatThrownBy(() -> service.reschedule("u", id, slot.id(), 0)).isInstanceOf(BusyTryAgainException.class);
    }

    @Test
    void theIdempotencyKeyIsLockedBeforeTheLookupAndBeforeAnyPlaceIsTaken() {
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));

        service.book("u", slot.id(), "k");

        InOrder order = inOrder(appointments, reservation);
        order.verify(appointments).lockIdempotencyKey(donor, "k");
        order.verify(appointments).findByIdempotencyKey(donor, "k");
        order.verify(reservation).reserve(slot.id());
        order.verify(appointments).insert(any(), eq("k"));
    }

    @Test
    void cancelFollowsTheLockOrderAppointmentThenPointThenSlotBeforeItReleases() {
        Appointment booked = Appointment.book(donor, slot);
        when(appointments.findOwnedForUpdate(booked.getId(), donor)).thenReturn(Optional.of(booked));
        when(reservation.release(slot.id())).thenReturn(true);

        service.cancel("u", booked.getId());

        InOrder order = inOrder(appointments, reservation);
        order.verify(appointments).findOwnedForUpdate(booked.getId(), donor);
        order.verify(reservation).lockInOrder(List.of(slot.id()));
        order.verify(reservation).release(slot.id());
        order.verify(appointments).update(booked);
    }

    @Test
    void cancellingACancelledAppointmentLocksAndReleasesNothing() {
        Appointment cancelled = Appointment.restore(AppointmentId.newId(), donor, slot.id(), slot.pointId(),
                slot.startsAt(), AppointmentStatus.CANCELLED, CancelReason.DONOR, 1);
        when(appointments.findOwnedForUpdate(cancelled.getId(), donor)).thenReturn(Optional.of(cancelled));

        assertThat(service.cancel("u", cancelled.getId())).isSameAs(cancelled);

        verify(reservation, never()).lockInOrder(any());
        verify(reservation, never()).release(any());
    }

    // "Started" is the database clock's call: the service clock (2090-06-01, before the slot) is not consulted.
    @Test
    void aSlotThatStartedAccordingToTheDatabaseClockCannotBeCancelledOrMovedWhateverTheServiceClockSays() {
        Appointment booked = Appointment.book(donor, slot);
        when(appointments.findOwnedForUpdate(booked.getId(), donor)).thenReturn(Optional.of(booked));
        when(reservation.databaseNow()).thenReturn(slot.startsAt());
        when(slots.findById(any())).thenReturn(Optional.of(slot));

        assertThatThrownBy(() -> service.cancel("u", booked.getId())).isInstanceOf(SlotInPastException.class);
        assertThatThrownBy(() -> service.reschedule("u", booked.getId(), slot.id(), booked.getVersion()))
                .isInstanceOf(SlotInPastException.class);

        verify(reservation, never()).release(any());
    }

    @Test
    void aSlotThatHasNotStartedAccordingToTheDatabaseClockCanBeCancelledEvenIfTheServiceClockIsLater() {
        Clock later = Clock.fixed(slot.startsAt().plusSeconds(86400), ZoneOffset.UTC);
        BookingService lateService = new BookingService(TransactionOperations.withoutTransaction(), eligibilities,
                appointments, slots, reservation, events, new PostgresFailureClassifier(), later, meters);
        Appointment booked = Appointment.book(donor, slot);
        when(appointments.findOwnedForUpdate(booked.getId(), donor)).thenReturn(Optional.of(booked));
        when(reservation.release(slot.id())).thenReturn(true);

        lateService.cancel("u", booked.getId());

        verify(reservation).release(slot.id());
    }

    @Test
    void theSerializationFailureIsRetriedToo() {
        when(slots.findById(slot.id())).thenThrow(new CannotAcquireLockException("serialization",
                new SQLException("could not serialize access", "40001"))).thenReturn(Optional.of(slot));

        assertThat(service.book("u", slot.id(), "k").getSlotId()).isEqualTo(slot.id());

        assertThat(retryCount()).isEqualTo(1.0);
    }

    @Test
    void aLockTimeoutIsNotRetriedAndBecomesBusyTryAgain() {
        CannotAcquireLockException timeout = new CannotAcquireLockException("lock timeout",
                new SQLException("canceling statement due to lock timeout", "55P03"));
        when(slots.findById(slot.id())).thenThrow(timeout);

        assertThatThrownBy(() -> service.book("u", slot.id(), "k")).isInstanceOf(BusyTryAgainException.class)
                .hasCause(timeout)
                .satisfies(e -> assertThat(((BusyTryAgainException) e).code()).isEqualTo("busy-try-again"));

        assertThat(retryCount()).isZero();
    }

    @Test
    void otherFailuresAreNotRetriedNorRemapped() {
        IllegalStateException other = new IllegalStateException("boom", new SQLException("x", "23505"));
        when(slots.findById(slot.id())).thenThrow(other);

        assertThatThrownBy(() -> service.book("u", slot.id(), "k")).isSameAs(other);

        assertThat(retryCount()).isZero();
    }

    @Test
    void anIneligibleDonorNeverReachesTheReservation() {
        when(eligibilities.findByUserId("u")).thenReturn(Optional.of(
                new Eligibility(donor, "u", false, LocalDate.of(2090, 7, 1), true, 2)));
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));

        assertThatThrownBy(() -> service.book("u", slot.id(), "k")).isInstanceOf(NotEligibleException.class);

        verify(reservation, never()).reserve(any());
    }

    @Test
    void aDeferredDonorWhoseDatePassedIsRejectedWithoutDate() {
        // eligible = false with a date that is not in the future (today is 2090-06-01): deferred for another reason.
        when(eligibilities.findByUserId("u")).thenReturn(Optional.of(
                new Eligibility(donor, "u", false, LocalDate.of(2090, 5, 1), true, 2)));
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));

        assertThatThrownBy(() -> service.book("u", slot.id(), "k")).isInstanceOf(NotEligibleException.class)
                .satisfies(e -> assertThat(((NotEligibleException) e).nextEligibleDate()).isNull());

        verify(reservation, never()).reserve(any());
    }

    @Test
    void theSameKeyForAnotherSlotIsRefusedAndTakesNothing() {
        Slot other = Slot.open(new SlotId(UUID.randomUUID()), slot.pointId(), slot.startsAt().plusSeconds(86400), 2);
        Appointment stored = Appointment.book(donor, slot);
        when(appointments.findByIdempotencyKey(donor, "k")).thenReturn(Optional.of(stored));

        assertThat(service.book("u", slot.id(), "k")).isSameAs(stored);
        assertThatThrownBy(() -> service.book("u", other.id(), "k")).isInstanceOf(IdempotencyKeyReusedException.class);

        verify(reservation, never()).reserve(any());
    }

    // The database can report "same key in parallel" through the day index of RN-02 instead of the key index.
    @Test
    void aRaceReportedAsAlreadyBookedIsTheStoredAppointmentWhenTheKeyHasOneNow() {
        Appointment stored = Appointment.book(donor, slot);
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));
        when(appointments.findByIdempotencyKey(donor, "k")).thenReturn(Optional.empty(), Optional.of(stored));
        doThrow(new AlreadyBookedException(donor)).when(appointments).insert(any(), any());

        assertThat(service.book("u", slot.id(), "k")).isSameAs(stored);
    }

    @Test
    void aGenuineAlreadyBookedWithoutAStoredKeyIsPassedOnUnchanged() {
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));
        doThrow(new AlreadyBookedException(donor)).when(appointments).insert(any(), any());

        assertThatThrownBy(() -> service.book("u", slot.id(), "k")).isInstanceOf(AlreadyBookedException.class);
    }

    // --- events: one per real change, after the change, never for a replay or a failure -----------------------

    @Test
    void aNewBookingAnnouncesBookedAfterTheInsert() {
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));

        Appointment booked = service.book("u", slot.id(), "k");

        InOrder order = inOrder(appointments, events);
        order.verify(appointments).insert(booked, "k");
        order.verify(events).booked(booked);
        verifyNoMoreInteractions(events);
    }

    @Test
    void aReplayOfTheKeyAnnouncesNothing() {
        Appointment stored = Appointment.book(donor, slot);
        when(appointments.findByIdempotencyKey(donor, "k")).thenReturn(Optional.of(stored));

        service.book("u", slot.id(), "k");

        verifyNoInteractions(events);
    }

    @Test
    void aBookingThatLostTheRaceOrWasRefusedAnnouncesNothing() {
        Appointment stored = Appointment.book(donor, slot);
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));
        when(appointments.findByIdempotencyKey(donor, "k")).thenReturn(Optional.empty(), Optional.of(stored));
        doThrow(new AlreadyBookedException(donor)).when(appointments).insert(any(), any());
        service.book("u", slot.id(), "k");

        when(reservation.reserve(slot.id())).thenReturn(SlotReservation.Outcome.SLOT_FULL);
        assertThatThrownBy(() -> service.book("u", slot.id(), "other-key"))
                .isInstanceOf(ec.yawar.appointments.domain.SlotFullException.class);

        verifyNoInteractions(events);
    }

    @Test
    void cancellingAnnouncesTheCancelledAppointmentOnceAndARepeatAnnouncesNothing() {
        Appointment booked = Appointment.book(donor, slot);
        Appointment written = Appointment.restore(booked.getId(), donor, slot.id(), slot.pointId(), slot.startsAt(),
                AppointmentStatus.CANCELLED, CancelReason.DONOR, 1);
        when(appointments.findOwnedForUpdate(booked.getId(), donor)).thenReturn(Optional.of(booked));
        when(reservation.release(slot.id())).thenReturn(true);
        when(appointments.update(booked)).thenReturn(written);

        service.cancel("u", booked.getId());
        service.cancel("u", booked.getId());

        verify(events, times(1)).cancelled(written);
        verifyNoMoreInteractions(events);
    }

    @Test
    void reschedulingAnnouncesTheMoveWithTheOldPlaceAndTheNewAppointment() {
        Slot target = Slot.open(new SlotId(UUID.randomUUID()), PointId.newId(), slot.startsAt().plusSeconds(86400), 2);
        Appointment booked = Appointment.book(donor, slot);
        Appointment written = Appointment.restore(booked.getId(), donor, target.id(), target.pointId(),
                target.startsAt(), AppointmentStatus.BOOKED, null, 1);
        when(appointments.findOwnedForUpdate(booked.getId(), donor)).thenReturn(Optional.of(booked));
        when(slots.findById(target.id())).thenReturn(Optional.of(target));
        when(eligibilities.findByDonorId(donor))
                .thenReturn(Optional.of(new Eligibility(donor, "u", true, null, true, 1)));
        when(reservation.reserve(target.id())).thenReturn(SlotReservation.Outcome.RESERVED);
        when(reservation.release(slot.id())).thenReturn(true);
        when(appointments.update(booked)).thenReturn(written);

        service.reschedule("u", booked.getId(), target.id(), 0);

        verify(events).rescheduled(new AppointmentEvents.Placement(slot.id(), slot.pointId(),
                Appointment.localDateOf(slot.startsAt())), written);
        verifyNoMoreInteractions(events);
    }

    @Test
    void reschedulingToTheCurrentSlotAnnouncesNothing() {
        Appointment booked = Appointment.book(donor, slot);
        when(appointments.findOwnedForUpdate(booked.getId(), donor)).thenReturn(Optional.of(booked));
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));

        service.reschedule("u", booked.getId(), slot.id(), 0);

        verifyNoInteractions(events);
    }

    @Test
    void anUnknownCallerCannotTellAnotherDonorsAppointmentFromAMissingOne() {
        when(eligibilities.findByUserId("stranger")).thenReturn(Optional.empty());
        AppointmentId id = AppointmentId.newId();

        assertThatThrownBy(() -> service.cancel("stranger", id)).isInstanceOf(AppointmentNotFoundException.class);
        assertThatThrownBy(() -> service.reschedule("stranger", id, slot.id(), 0))
                .isInstanceOf(AppointmentNotFoundException.class);

        verify(appointments, never()).findOwnedForUpdate(any(), any());
    }

    @Test
    void theAppointmentIsLookedUpTogetherWithItsOwnerSoAForeignOneIsNotFound() {
        AppointmentId id = AppointmentId.newId();
        when(appointments.findOwnedForUpdate(id, donor)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.cancel("u", id)).isInstanceOf(AppointmentNotFoundException.class);

        verify(appointments).findOwnedForUpdate(id, donor);
        verify(reservation, never()).release(any());
    }

    @Test
    void everyAttemptRunsInANewTransaction() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        BookingService real = new BookingService(manager, eligibilities, appointments, slots, reservation,
                events, new PostgresFailureClassifier(), CLOCK, meters);
        when(slots.findById(slot.id())).thenReturn(Optional.of(slot));

        real.book("u", slot.id(), "k");

        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(manager).getTransaction(definition.capture());
        assertThat(definition.getValue().getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    void theClassifierReadsTheSqlStateAnywhereInTheCauseChain() {
        PostgresFailureClassifier classifier = new PostgresFailureClassifier();

        assertThat(classifier.classify(new RuntimeException(new SQLException("x", "40001"))))
                .isEqualTo(Kind.RETRYABLE);
        assertThat(classifier.classify(deadlock()))
                .isEqualTo(Kind.RETRYABLE);
        assertThat(classifier.classify(new RuntimeException(new RuntimeException(new SQLException("x", "55P03")))))
                .isEqualTo(Kind.LOCK_TIMEOUT);
        assertThat(classifier.classify(new RuntimeException(new SQLException("x", "23505"))))
                .isEqualTo(Kind.OTHER);
        assertThat(classifier.classify(new SQLException("no state")))
                .isEqualTo(Kind.OTHER);
        assertThat(classifier.classify(new IllegalStateException("no cause")))
                .isEqualTo(Kind.OTHER);
    }
}
