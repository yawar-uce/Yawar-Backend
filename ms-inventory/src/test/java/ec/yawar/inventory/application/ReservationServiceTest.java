package ec.yawar.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.inventory.application.InventorySettings.ColdChainAction;
import ec.yawar.inventory.application.ReservationService.ReservationNotFoundException;
import ec.yawar.inventory.application.ReservationService.ReserveRequest;
import ec.yawar.inventory.application.ReservationService.SagaCommand;
import ec.yawar.inventory.application.port.out.InventoryEvents.CommandRejected;
import ec.yawar.inventory.application.port.out.InventoryEvents.CommandRejection;
import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.application.port.out.ReservationRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.InvalidReservationStateException;
import ec.yawar.inventory.domain.Reservation.RejectionReason;
import ec.yawar.inventory.domain.Reservation.ReleaseReason;
import ec.yawar.inventory.domain.Reservation.Status;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** The saga side of the inventory with the ports mocked: decisions, idempotency and what is announced. */
@ExtendWith(MockitoExtension.class)
class ReservationServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final UUID BANK = UUID.randomUUID();

    @Mock BloodUnitRepository units;
    @Mock ReservationRepository reservations;
    @Mock InventoryEvents events;
    @Mock StockMonitor stock;

    ReservationService service;

    @BeforeEach
    void setUp() {
        service = new ReservationService(units, reservations, events, stock,
                new InventorySettings(TTL, ColdChainAction.QUARANTINE, Duration.ofDays(7), 100),
                Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(reservations.insert(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(reservations.save(any()))
                .thenAnswer(call -> ((Reservation) call.getArgument(0)).withVersion(1));
        lenient().when(units.save(any())).thenAnswer(call -> {
            BloodUnit unit = call.getArgument(0);
            return unit.withVersion(unit.version() + 1);
        });
    }

    private static BloodUnit available(int expiresInDays) {
        return BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BloodType.O_POS,
                Component.RBC, NOW.minus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(expiresInDays)),
                UnitStatus.AVAILABLE, BANK, null, null, null, null, 1);
    }

    private static BloodUnit heldBy(UUID reservation, UnitStatus status) {
        return BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BloodType.O_POS,
                Component.RBC, NOW.minus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(10)), status, BANK, null,
                reservation, null, null, 2);
    }

    private static ReserveRequest request(int quantity) {
        return new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), null, BloodType.O_POS, Component.RBC,
                quantity);
    }

    private static Reservation stored(UUID id, Status status, int quantity) {
        return new Reservation(id, UUID.randomUUID(), null, BloodType.O_POS, Component.RBC, quantity, status, null,
                status == Status.CONFIRMED ? NOW.plus(TTL) : null, 0);
    }

    // --- reserve ------------------------------------------------------------------------------------------------

    @Test
    void aReservationWithEnoughStockIsConfirmedWithExactlyTheUnitsTheFefoQueryGave() {
        ReserveRequest request = request(2);
        BloodUnit first = available(3);
        BloodUnit second = available(5);
        when(reservations.findByIdForUpdate(request.reservationId())).thenReturn(Optional.empty());
        when(units.lockAvailableFefo(BloodType.O_POS, Component.RBC, null, 2, NOW))
                .thenReturn(List.of(first, second));

        Reservation result = service.reserve(request);

        assertThat(result.status()).isEqualTo(Status.CONFIRMED);
        assertThat(result.expiresAt()).isEqualTo(NOW.plus(TTL));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BloodUnit>> reserved = ArgumentCaptor.forClass(List.class);
        verify(events).unitsReserved(eq(result), reserved.capture());
        assertThat(reserved.getValue()).extracting(BloodUnit::id).containsExactly(first.id(), second.id());
        assertThat(reserved.getValue()).allSatisfy(unit -> {
            assertThat(unit.status()).isEqualTo(UnitStatus.RESERVED);
            assertThat(unit.reservationId()).isEqualTo(request.reservationId());
            assertThat(unit.version()).isEqualTo(2);
        });
        verify(stock).evaluate(List.of(new StockKey(BANK, BloodType.O_POS, Component.RBC),
                new StockKey(BANK, BloodType.O_POS, Component.RBC)));
        verify(events, never()).reservationRejected(any());
    }

    @Test
    void withFewerUnitsThanAskedNothingIsReservedAndTheReservationIsRejected() {
        ReserveRequest request = request(3);
        when(reservations.findByIdForUpdate(request.reservationId())).thenReturn(Optional.empty());
        when(units.lockAvailableFefo(any(), any(), any(), anyInt(), any()))
                .thenReturn(List.of(available(3), available(5)));

        Reservation result = service.reserve(request);

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        assertThat(result.rejectionReason()).isEqualTo(RejectionReason.INSUFFICIENT_STOCK);
        verify(events).reservationRejected(result);
        verify(units, never()).save(any());
        verify(events, never()).unitsReserved(any(), any());
        verifyNoInteractions(stock);
    }

    @Test
    void theSiteOfTheRequestIsPassedToTheFefoQuery() {
        ReserveRequest request = new ReserveRequest(UUID.randomUUID(), UUID.randomUUID(), BANK, BloodType.O_POS,
                Component.RBC, 1);
        when(reservations.findByIdForUpdate(request.reservationId())).thenReturn(Optional.empty());
        when(units.lockAvailableFefo(BloodType.O_POS, Component.RBC, BANK, 1, NOW))
                .thenReturn(List.of(available(3)));

        assertThat(service.reserve(request).status()).isEqualTo(Status.CONFIRMED);
    }

    @Test
    void aRepeatedReserveReturnsTheStoredDecisionAndTouchesNothing() {
        ReserveRequest request = request(2);
        Reservation known = stored(request.reservationId(), Status.CONFIRMED, 2);
        when(reservations.findByIdForUpdate(request.reservationId())).thenReturn(Optional.of(known));

        assertThat(service.reserve(request)).isSameAs(known);

        verifyNoInteractions(units, events, stock);
        verify(reservations, never()).insert(any());
    }

    @Test
    void aReserveThatArrivesAfterItsReleaseIsRefusedByTheTombstone() {
        ReserveRequest request = request(1);
        when(reservations.findByIdForUpdate(request.reservationId()))
                .thenReturn(Optional.of(Reservation.tombstone(request.reservationId())));

        Reservation result = service.reserve(request);

        assertThat(result.isTombstone()).isTrue();
        verifyNoInteractions(units, events);
    }

    @Test
    void aReserveRequestChecksItsQuantity() {
        assertThatThrownBy(() -> request(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request(ReserveRequest.MAX_QUANTITY + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- release ------------------------------------------------------------------------------------------------

    @Test
    void releasingAConfirmedReservationFreesItsUnitsAndAnnouncesIt() {
        UUID id = UUID.randomUUID();
        BloodUnit held = heldBy(id, UnitStatus.RESERVED);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(stored(id, Status.CONFIRMED, 1)));
        when(units.lockByReservation(id)).thenReturn(List.of(held));

        service.release(id);

        assertThat(held.status()).isEqualTo(UnitStatus.AVAILABLE);
        ArgumentCaptor<Reservation> released = ArgumentCaptor.forClass(Reservation.class);
        verify(events).reservationReleased(released.capture(), eq(ReleaseReason.REQUESTED), eq(List.of(held.id())));
        assertThat(released.getValue().status()).isEqualTo(Status.RELEASED);
        verify(stock).evaluate(List.of(new StockKey(BANK, BloodType.O_POS, Component.RBC)));
    }

    @Test
    void releasingTwiceOrReleasingARejectedReservationChangesNothing() {
        UUID released = UUID.randomUUID();
        UUID rejected = UUID.randomUUID();
        when(reservations.findByIdForUpdate(released)).thenReturn(Optional.of(stored(released, Status.RELEASED, 1)));
        when(reservations.findByIdForUpdate(rejected)).thenReturn(Optional.of(stored(rejected, Status.REJECTED, 1)));

        service.release(released);
        service.release(rejected);

        verifyNoInteractions(units, events, stock);
        verify(reservations, never()).save(any());
    }

    @Test
    void aReleaseForAnUnknownReservationLeavesATombstone() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.empty());

        service.release(id);

        ArgumentCaptor<Reservation> inserted = ArgumentCaptor.forClass(Reservation.class);
        verify(reservations).insert(inserted.capture());
        assertThat(inserted.getValue().isTombstone()).isTrue();
        assertThat(inserted.getValue().id()).isEqualTo(id);
        verifyNoInteractions(events);
    }

    @Test
    void aDispatchedReservationCannotBeReleased() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(stored(id, Status.DISPATCHED, 1)));

        assertThatThrownBy(() -> service.release(id)).isInstanceOf(InvalidReservationStateException.class);
        verifyNoInteractions(events);
    }

    @Test
    void theSweepReleasesExpiredReservationsWithReasonExpired() {
        UUID id = UUID.randomUUID();
        BloodUnit held = heldBy(id, UnitStatus.RESERVED);
        when(reservations.lockExpired(NOW, 100)).thenReturn(List.of(stored(id, Status.CONFIRMED, 1)));
        when(units.lockByReservation(id)).thenReturn(List.of(held));

        assertThat(service.releaseExpired()).isEqualTo(1);

        verify(events).reservationReleased(any(), eq(ReleaseReason.EXPIRED), eq(List.of(held.id())));
    }

    // --- dispatch and delivery ----------------------------------------------------------------------------------

    @Test
    void confirmingTheDispatchMovesEveryUnitToInTransit() {
        UUID id = UUID.randomUUID();
        BloodUnit a = heldBy(id, UnitStatus.RESERVED);
        BloodUnit b = heldBy(id, UnitStatus.RESERVED);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(stored(id, Status.CONFIRMED, 2)));
        when(units.lockByReservation(id)).thenReturn(List.of(a, b));

        service.confirmDispatch(id);

        assertThat(List.of(a, b)).allMatch(unit -> unit.status() == UnitStatus.IN_TRANSIT);
        ArgumentCaptor<Reservation> dispatched = ArgumentCaptor.forClass(Reservation.class);
        verify(events).dispatchConfirmed(dispatched.capture(), eq(List.of(a.id(), b.id())));
        assertThat(dispatched.getValue().status()).isEqualTo(Status.DISPATCHED);
    }

    @Test
    void aRepeatedDispatchChangesNothing() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(stored(id, Status.DISPATCHED, 2)));

        service.confirmDispatch(id);

        verifyNoInteractions(units, events);
    }

    @Test
    void aDispatchOfAReleasedOrUnknownReservationIsRefused() {
        UUID released = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        when(reservations.findByIdForUpdate(released)).thenReturn(Optional.of(stored(released, Status.RELEASED, 2)));
        when(reservations.findByIdForUpdate(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmDispatch(released))
                .isInstanceOf(InvalidReservationStateException.class);
        assertThatThrownBy(() -> service.confirmDispatch(unknown)).isInstanceOf(ReservationNotFoundException.class);
        verifyNoInteractions(events);
    }

    @Test
    void aDispatchThatWouldShipFewerUnitsThanReservedIsRefused() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(stored(id, Status.CONFIRMED, 2)));
        when(units.lockByReservation(id)).thenReturn(List.of(heldBy(id, UnitStatus.RESERVED)));

        assertThatThrownBy(() -> service.confirmDispatch(id)).isInstanceOf(InvalidReservationStateException.class);
        verify(units, never()).save(any());
    }

    @Test
    void confirmingTheDeliveryMovesEveryUnitToDelivered() {
        UUID id = UUID.randomUUID();
        BloodUnit unit = heldBy(id, UnitStatus.IN_TRANSIT);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(stored(id, Status.DISPATCHED, 1)));
        when(units.lockByReservation(id)).thenReturn(List.of(unit));

        service.confirmDelivery(id);

        assertThat(unit.status()).isEqualTo(UnitStatus.DELIVERED);
        verify(events).unitsDelivered(any(), eq(List.of(unit.id())));
    }

    @Test
    void aDeliveryBeforeTheDispatchIsRefusedAndARepeatedOneChangesNothing() {
        UUID confirmed = UUID.randomUUID();
        UUID delivered = UUID.randomUUID();
        when(reservations.findByIdForUpdate(confirmed))
                .thenReturn(Optional.of(stored(confirmed, Status.CONFIRMED, 1)));
        when(reservations.findByIdForUpdate(delivered))
                .thenReturn(Optional.of(stored(delivered, Status.DELIVERED, 1)));

        assertThatThrownBy(() -> service.confirmDelivery(confirmed))
                .isInstanceOf(InvalidReservationStateException.class);
        service.confirmDelivery(delivered);

        verifyNoInteractions(units, events);
    }

    // --- saga commands that break a business rule are answered with a rejection -------------------------------

    @Test
    void aDispatchOfAnUnknownReservationIsRejectedAndWritesNothing() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.empty());

        Optional<CommandRejected> result = service.handle(SagaCommand.of(SagaCommand.Type.DISPATCH, id));

        CommandRejected expected = new CommandRejected("inventory.dispatch", id, null,
                CommandRejection.RESERVATION_NOT_FOUND, "reservation-not-found");
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 0L);
        verifyNoInteractions(units, stock);
        verify(reservations, never()).insert(any());
        verify(reservations, never()).save(any());
    }

    @Test
    void aDeliveryOfAnUnknownReservationIsRejected() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.empty());

        Optional<CommandRejected> result = service.handle(SagaCommand.of(SagaCommand.Type.DELIVER, id));

        CommandRejected expected = new CommandRejected("inventory.deliver", id, null,
                CommandRejection.RESERVATION_NOT_FOUND, "reservation-not-found");
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 0L);
        verifyNoInteractions(units, stock);
    }

    /** A command is answered, never thrown back: an exception here would send the message to the retry queue. */
    private Optional<CommandRejected> answerTo(SagaCommand command) {
        try {
            return service.handle(command);
        } catch (RuntimeException e) {
            throw new AssertionError("the command was not answered, it threw " + e, e);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"REJECTED", "RELEASED"})
    void aDispatchOfARejectedOrReleasedReservationIsRejectedWithItsRequest(Status status) {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, status, 2).withVersion(3);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.DISPATCH, id));

        CommandRejected expected = new CommandRejected("inventory.dispatch", id, reservation.requestId(),
                CommandRejection.INVALID_RESERVATION_STATE, "invalid-reservation-state");
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 3L);
        verifyNoInteractions(units, stock);
        verify(reservations, never()).save(any());
    }

    @Test
    void aDeliveryBeforeTheDispatchIsRejected() {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, Status.CONFIRMED, 1);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.DELIVER, id));

        CommandRejected expected = new CommandRejected("inventory.deliver", id, reservation.requestId(),
                CommandRejection.INVALID_RESERVATION_STATE, "invalid-reservation-state");
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 0L);
        verifyNoInteractions(units, stock);
        verify(reservations, never()).save(any());
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"DISPATCHED", "DELIVERED"})
    void aReleaseAfterTheUnitsLeftIsRejectedAndFreesNothing(Status status) {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, status, 1).withVersion(2);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.RELEASE, id));

        CommandRejected expected = new CommandRejected("inventory.release", id, reservation.requestId(),
                CommandRejection.INVALID_RESERVATION_STATE, "invalid-reservation-state");
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 2L);
        verifyNoInteractions(units, stock);
        verify(reservations, never()).save(any());
    }

    private static BloodUnit expiredHeldBy(UUID reservation) {
        return BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BloodType.O_POS,
                Component.RBC, NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofHours(1)), UnitStatus.RESERVED,
                BANK, null, reservation, null, null, 2);
    }

    @ParameterizedTest
    @CsvSource({"true, unit-expired", "false, invalid-unit-transition"})
    void aDispatchWithAUnitThatCannotLeaveIsRejected(boolean expired, String code) {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, Status.CONFIRMED, 1);
        BloodUnit unit = expired ? expiredHeldBy(id) : heldBy(id, UnitStatus.IN_TRANSIT);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));
        when(units.lockByReservation(id)).thenReturn(List.of(unit));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.DISPATCH, id));

        CommandRejected expected = new CommandRejected("inventory.dispatch", id, reservation.requestId(),
                CommandRejection.UNIT_NOT_ELIGIBLE, code);
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 0L);
        verify(events, never()).dispatchConfirmed(any(), any());
    }

    @Test
    void aRejectedDispatchLeavesNoUnitHalfMoved() {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, Status.CONFIRMED, 2);
        BloodUnit canLeave = heldBy(id, UnitStatus.RESERVED);
        BloodUnit cannotLeave = expiredHeldBy(id);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));
        when(units.lockByReservation(id)).thenReturn(List.of(canLeave, cannotLeave));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.DISPATCH, id));

        assertThat(result).map(CommandRejected::reason).contains(CommandRejection.UNIT_NOT_ELIGIBLE);
        // The rejection is committed with the transaction of the message: a unit saved before the refusal would
        // be committed with it, and the reservation would ship short.
        verify(units, never()).save(any());
        verify(reservations, never()).save(any());
        verify(events, never()).dispatchConfirmed(any(), any());
    }

    @Test
    void aRejectedReleaseLeavesNoUnitHalfFreed() {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, Status.CONFIRMED, 2);
        BloodUnit canBeFreed = heldBy(id, UnitStatus.RESERVED);
        BloodUnit alreadyLeft = heldBy(id, UnitStatus.IN_TRANSIT);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));
        when(units.lockByReservation(id)).thenReturn(List.of(canBeFreed, alreadyLeft));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.RELEASE, id));

        assertThat(result).map(CommandRejected::reason).contains(CommandRejection.UNIT_NOT_ELIGIBLE);
        // Every unit is validated before the first write: the refusal is committed with nothing else.
        verify(units, never()).save(any());
        verify(reservations, never()).save(any());
        verify(events, never()).reservationReleased(any(), any(), any());
        verifyNoInteractions(stock);
    }

    @Test
    void aRejectedDeliveryLeavesNoUnitHalfDelivered() {
        UUID id = UUID.randomUUID();
        Reservation reservation = stored(id, Status.DISPATCHED, 2);
        BloodUnit inTransit = heldBy(id, UnitStatus.IN_TRANSIT);
        BloodUnit neverLeft = heldBy(id, UnitStatus.RESERVED);
        when(reservations.findByIdForUpdate(id)).thenReturn(Optional.of(reservation));
        when(units.lockByReservation(id)).thenReturn(List.of(inTransit, neverLeft));

        Optional<CommandRejected> result = answerTo(SagaCommand.of(SagaCommand.Type.DELIVER, id));

        assertThat(result).map(CommandRejected::reason).contains(CommandRejection.UNIT_NOT_ELIGIBLE);
        // Every unit is validated before the first write: the refusal is committed with nothing else.
        verify(units, never()).save(any());
        verify(reservations, never()).save(any());
        verify(events, never()).unitsDelivered(any(), any());
    }

    @Test
    void aReserveThatArrivesAfterItsReleaseIsRejectedWithTheRequestOfTheCommand() {
        ReserveRequest request = request(1);
        when(reservations.findByIdForUpdate(request.reservationId()))
                .thenReturn(Optional.of(Reservation.tombstone(request.reservationId())));

        Optional<CommandRejected> result = answerTo(SagaCommand.reserve(request));

        CommandRejected expected = new CommandRejected("inventory.reserve", request.reservationId(),
                request.requestId(), CommandRejection.RELEASED_BEFORE_RESERVED, "released-before-reserved");
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 0L);
        verifyNoInteractions(units, stock);
        verify(events, never()).reservationRejected(any());
        verify(reservations, never()).insert(any());
    }

    @Test
    void notEnoughStockIsTheNormalRejectionOfAReserveNotACommandRejection() {
        ReserveRequest request = request(2);
        when(reservations.findByIdForUpdate(request.reservationId())).thenReturn(Optional.empty());
        when(units.lockAvailableFefo(any(), any(), any(), anyInt(), any())).thenReturn(List.of());

        assertThat(answerTo(SagaCommand.reserve(request))).isEmpty();

        verify(events).reservationRejected(any());
        verify(events, never()).commandRejected(any(), anyLong());
    }

    private static BloodUnit expiredAvailable() {
        return BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BloodType.O_POS,
                Component.RBC, NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofHours(1)), UnitStatus.AVAILABLE,
                BANK, null, null, null, null, 1);
    }

    @ParameterizedTest
    @CsvSource({"true, unit-expired", "false, invalid-unit-transition"})
    void aReserveWithAUnitThatCannotBeReservedIsRejectedAndWritesNothing(boolean expired, String code) {
        ReserveRequest request = request(2);
        BloodUnit canBeReserved = available(3);
        BloodUnit cannotBeReserved = expired ? expiredAvailable() : heldBy(UUID.randomUUID(), UnitStatus.RESERVED);
        when(reservations.findByIdForUpdate(request.reservationId())).thenReturn(Optional.empty());
        when(units.lockAvailableFefo(any(), any(), any(), anyInt(), any()))
                .thenReturn(List.of(canBeReserved, cannotBeReserved));

        Optional<CommandRejected> result = answerTo(SagaCommand.reserve(request));

        CommandRejected expected = new CommandRejected("inventory.reserve", request.reservationId(),
                request.requestId(), CommandRejection.UNIT_NOT_ELIGIBLE, code);
        assertThat(result).contains(expected);
        verify(events).commandRejected(expected, 0L);
        // All or nothing: the rejection commits with the transaction of the message, so nothing else may have been
        // written by then. No reservation row, no unit saved, no reserved event.
        verify(reservations, never()).insert(any());
        verify(units, never()).save(any());
        verify(events, never()).unitsReserved(any(), any());
        verify(events, never()).reservationRejected(any());
        verifyNoInteractions(stock);
    }

    @Test
    void onlyAReserveCommandCarriesAReserveRequest() {
        assertThatThrownBy(() -> new SagaCommand(SagaCommand.Type.RESERVE, UUID.randomUUID(), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SagaCommand(SagaCommand.Type.RELEASE, UUID.randomUUID(), request(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTechnicalFailureIsNotAnsweredSoThatTheMessageIsRetried() {
        UUID id = UUID.randomUUID();
        when(reservations.findByIdForUpdate(id)).thenThrow(new IllegalStateException("database is away"));

        assertThatThrownBy(() -> service.handle(SagaCommand.of(SagaCommand.Type.DELIVER, id)))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(events);
    }
}
