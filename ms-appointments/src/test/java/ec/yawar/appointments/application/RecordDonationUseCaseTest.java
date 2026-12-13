package ec.yawar.appointments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentNotBookableStateException;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.DonorNotReadyException;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.NotEligibleException;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import ec.yawar.appointments.infrastructure.persistence.PostgresFailureClassifier;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.support.TransactionOperations;

/** The order of the checks of recording a donation, with the ports replaced (no database). */
class RecordDonationUseCaseTest {

    /** 10:00 on 2090-06-14 in Guayaquil. */
    private static final Instant NOW = Instant.parse("2090-06-14T15:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2090, 6, 14);
    private static final String KEY = "intake-key-0001";

    private final EligibilityRepository eligibilities = mock(EligibilityRepository.class);
    private final AppointmentRepository appointments = mock(AppointmentRepository.class);
    private final SlotReservation reservation = mock(SlotReservation.class);
    private final AppointmentEvents events = mock(AppointmentEvents.class);
    private final DonorId donor = new DonorId(UUID.randomUUID());
    private final AppointmentId id = AppointmentId.newId();
    private final PointId point = PointId.newId();
    private RecordDonationUseCase useCase;

    @BeforeEach
    void setUp() {
        useCase = new RecordDonationUseCase(TransactionOperations.withoutTransaction(), eligibilities, appointments,
                reservation, events, new PostgresFailureClassifier(), new SimpleMeterRegistry(), Period.ofMonths(3));
        when(reservation.databaseNow()).thenReturn(NOW);
        when(appointments.findDonationByKey(KEY)).thenReturn(Optional.empty());
        when(appointments.lastDonationDate(donor)).thenReturn(Optional.empty());
        when(eligibilities.findByDonorId(donor)).thenReturn(Optional.of(eligibility(true, null, true)));
        when(appointments.complete(any())).thenAnswer(inv -> {
            Appointment a = inv.getArgument(0);
            return Appointment.restore(a.getId(), a.getDonorId(), a.getSlotId(), a.getPointId(), a.getStartsAt(),
                    a.getStatus(), a.getCancelReason(), a.getVersion() + 1);
        });
    }

    private Eligibility eligibility(boolean eligible, LocalDate next, boolean profileComplete) {
        return new Eligibility(donor, "user", eligible, next, profileComplete, 1);
    }

    private Appointment appointment(AppointmentStatus status, Instant startsAt) {
        return Appointment.restore(id, donor, new SlotId(UUID.randomUUID()), point, startsAt, status,
                status == AppointmentStatus.CANCELLED ? CancelReason.DONOR : null, 3);
    }

    private void stored(Appointment appointment) {
        when(appointments.findByIdForUpdate(id)).thenReturn(Optional.of(appointment));
    }

    @Test
    void theHappyPathRunsInTheDocumentedOrderAndPublishesOnce() {
        stored(appointment(AppointmentStatus.BOOKED, NOW));

        RecordDonationUseCase.Recorded recorded = useCase.record("staff-1", id, KEY);

        InOrder order = inOrder(appointments, reservation, eligibilities, events);
        order.verify(appointments).lockDonationKey(KEY);
        order.verify(appointments).findDonationByKey(KEY);
        order.verify(appointments).findByIdForUpdate(id);
        order.verify(reservation).databaseNow();
        order.verify(eligibilities).findByDonorId(donor);
        order.verify(appointments).lastDonationDate(donor);
        order.verify(appointments).complete(any());
        order.verify(appointments).insertDonation(recorded.donation(), KEY);
        order.verify(events).donationRecorded(recorded.donation(), 4);
        assertThat(recorded.appointmentVersion()).isEqualTo(4);
        assertThat(recorded.donation().date()).isEqualTo(TODAY);
        assertThat(recorded.donation().donatedAt()).isEqualTo(NOW);
        assertThat(recorded.donation().recordedBy()).isEqualTo("staff-1");
    }

    @Test
    void aReplayReturnsTheStoredDonationBeforeLockingTheAppointmentAndWritesNothing() {
        Donation stored = new Donation(UUID.randomUUID(), id, donor, point, NOW, TODAY, "staff-1");
        when(appointments.findDonationByKey(KEY)).thenReturn(Optional.of(stored));
        when(appointments.findById(id)).thenReturn(Optional.of(appointment(AppointmentStatus.COMPLETED, NOW)));

        RecordDonationUseCase.Recorded recorded = useCase.record("staff-1", id, KEY);

        assertThat(recorded.donation()).isEqualTo(stored);
        assertThat(recorded.appointmentVersion()).isEqualTo(3);
        verify(appointments, never()).findByIdForUpdate(any());
        verify(appointments, never()).complete(any());
        verify(appointments, never()).insertDonation(any(), any());
        verifyNoInteractions(events, eligibilities);
    }

    @Test
    void theSameKeyRepeatedByAnotherStaffMemberIsADonationAlreadyRecordedAndWritesNothing() {
        Donation stored = new Donation(UUID.randomUUID(), id, donor, point, NOW, TODAY, "staff-1");
        when(appointments.findDonationByKey(KEY)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> useCase.record("staff-2", id, KEY)).isInstanceOfSatisfying(
                Donation.IntakeRefusedException.class,
                e -> assertThat(e.refusal()).isEqualTo(Donation.Refusal.ALREADY_RECORDED));

        verify(appointments, never()).findByIdForUpdate(any());
        verify(appointments, never()).complete(any());
        verify(appointments, never()).insertDonation(any(), any());
        verifyNoInteractions(events, eligibilities);
    }

    @Test
    void aKeyOfAnotherAppointmentIsRefusedBeforeAnythingElseIsRead() {
        Donation other = new Donation(UUID.randomUUID(), AppointmentId.newId(), donor, point, NOW, TODAY, "staff-1");
        when(appointments.findDonationByKey(KEY)).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOf(IdempotencyKeyReusedException.class);

        verify(appointments, never()).findByIdForUpdate(any());
        verifyNoInteractions(events, eligibilities);
    }

    @Test
    void anUnknownAppointmentIsNotFound() {
        when(appointments.findByIdForUpdate(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOf(AppointmentNotFoundException.class);

        verifyNoInteractions(events, eligibilities);
    }

    @Test
    void theStateIsCheckedBeforeTheDayAndBeforeAnyEligibilityRead() {
        // Completed and dated another day: already recorded wins over not today.
        stored(appointment(AppointmentStatus.COMPLETED, NOW.minusSeconds(3 * 86_400)));
        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOfSatisfying(
                Donation.IntakeRefusedException.class, e -> assertThat(e.code()).isEqualTo("donation-already-recorded"));

        stored(appointment(AppointmentStatus.CANCELLED, NOW));
        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY))
                .isInstanceOf(AppointmentNotBookableStateException.class);

        verifyNoInteractions(events, eligibilities);
        verify(appointments, never()).complete(any());
    }

    @Test
    void theDayIsCheckedBeforeTheEligibility() {
        stored(appointment(AppointmentStatus.BOOKED, NOW.plusSeconds(86_400)));

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOfSatisfying(
                Donation.IntakeRefusedException.class, e -> assertThat(e.code()).isEqualTo("appointment-not-today"));

        verifyNoInteractions(eligibilities, events);
    }

    @Test
    void theDayIsTheLocalOneNotTheUtcOne() {
        // 23:30 local on 2090-06-14 is 04:30 UTC on 2090-06-15; an appointment of that local evening is today.
        Instant lateEvening = Instant.parse("2090-06-15T04:30:00Z");
        when(reservation.databaseNow()).thenReturn(lateEvening);
        stored(appointment(AppointmentStatus.BOOKED, Instant.parse("2090-06-15T03:00:00Z")));

        assertThat(useCase.record("staff-1", id, KEY).donation().date()).isEqualTo(TODAY);
    }

    @Test
    void withoutAnEligibilityRowTheDonorIsNotReady() {
        stored(appointment(AppointmentStatus.BOOKED, NOW));
        when(eligibilities.findByDonorId(donor)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOf(DonorNotReadyException.class);

        verify(appointments, never()).complete(any());
        verifyNoInteractions(events);
    }

    @Test
    void anIncompleteProfileIsRefusedBeforeTheEligibilityRuleEvenForAnIneligibleDonor() {
        stored(appointment(AppointmentStatus.BOOKED, NOW));
        when(eligibilities.findByDonorId(donor)).thenReturn(Optional.of(eligibility(false, null, false)));

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOfSatisfying(
                Donation.IntakeRefusedException.class, e -> assertThat(e.code()).isEqualTo("profile-incomplete"));

        verify(appointments, never()).lastDonationDate(any());
        verify(appointments, never()).complete(any());
        verifyNoInteractions(events);
    }

    @Test
    void aDeferredDonorIsNotEligibleTodayAndCarriesTheNextDate() {
        stored(appointment(AppointmentStatus.BOOKED, NOW));
        LocalDate next = TODAY.plusDays(20);
        when(eligibilities.findByDonorId(donor)).thenReturn(Optional.of(eligibility(false, next, true)));

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOfSatisfying(NotEligibleException.class,
                e -> assertThat(e.nextEligibleDate()).isEqualTo(next));

        verify(appointments, never()).complete(any());
        verifyNoInteractions(events);
    }

    @Test
    void aRecentLocalDonationRefusesEvenWhenTheProjectionSaysEligible() {
        stored(appointment(AppointmentStatus.BOOKED, NOW));
        when(appointments.lastDonationDate(donor)).thenReturn(Optional.of(TODAY.minusMonths(3).plusDays(1)));

        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOfSatisfying(NotEligibleException.class,
                e -> assertThat(e.nextEligibleDate()).isEqualTo(TODAY.plusDays(1)));

        verify(appointments, never()).complete(any());
        verify(appointments, never()).insertDonation(any(), any());
        verifyNoInteractions(events);
    }

    @Test
    void aDonationExactlyOneIntervalAgoIsAccepted() {
        stored(appointment(AppointmentStatus.BOOKED, NOW));
        when(appointments.lastDonationDate(donor)).thenReturn(Optional.of(TODAY.minusMonths(3)));

        assertThat(useCase.record("staff-1", id, KEY).donation().appointmentId()).isEqualTo(id);
    }

    @Test
    void whenNothingIsWrittenNothingElseIsTouched() {
        stored(appointment(AppointmentStatus.BOOKED, NOW.plusSeconds(86_400)));
        assertThatThrownBy(() -> useCase.record("staff-1", id, KEY)).isInstanceOf(Donation.IntakeRefusedException.class);

        verify(appointments).lockDonationKey(KEY);
        verify(appointments).findDonationByKey(KEY);
        verify(appointments).findByIdForUpdate(id);
        verifyNoMoreInteractions(appointments);
    }
}
