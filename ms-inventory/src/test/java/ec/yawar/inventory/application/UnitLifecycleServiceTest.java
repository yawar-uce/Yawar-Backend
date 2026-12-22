package ec.yawar.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.inventory.application.InventorySettings.ColdChainAction;
import ec.yawar.inventory.application.UnitLifecycleService.UnitNotFoundException;
import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.BloodUnitRepository.StaleUnitVersionException;
import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.application.port.out.InventoryEvents.BlockCause;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.InvalidUnitTransitionException;
import ec.yawar.inventory.domain.UnitRuleException;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** The life of a unit outside the saga, with the ports mocked. */
@ExtendWith(MockitoExtension.class)
class UnitLifecycleServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final UUID BANK = UUID.randomUUID();
    private static final UUID FRIDGE = UUID.randomUUID();
    private static final StockKey KEY = new StockKey(BANK, BloodType.A_POS, Component.WHOLE_BLOOD);

    @Mock BloodUnitRepository units;
    @Mock InventoryEvents events;
    @Mock ReservationService reservations;
    @Mock StockMonitor stock;

    UnitLifecycleService service;

    @BeforeEach
    void setUp() {
        service = service(ColdChainAction.QUARANTINE);
        lenient().when(units.insert(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(units.save(any())).thenAnswer(call -> {
            BloodUnit unit = call.getArgument(0);
            return unit.withVersion(unit.version() + 1);
        });
    }

    private UnitLifecycleService service(ColdChainAction action) {
        return new UnitLifecycleService(units, events, reservations, stock,
                new InventorySettings(Duration.ofMinutes(30), action, Duration.ofDays(7), 100),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static BloodUnit unit(UnitStatus status, BloodType type, UUID reservation, int expiresInDays) {
        return BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), type,
                Component.WHOLE_BLOOD, NOW.minus(Duration.ofDays(40)), NOW.plus(Duration.ofDays(expiresInDays)),
                status, BANK, FRIDGE, reservation, null, null, 3);
    }

    private BloodUnit locked(BloodUnit unit) {
        when(units.findByIdForUpdate(unit.id())).thenReturn(Optional.of(unit));
        return unit;
    }

    // --- registration -------------------------------------------------------------------------------------------

    @Test
    void aRecordedDonationCreatesOneWholeBloodUnitInQuarantineAtTheDonationPoint() {
        UUID donation = UUID.randomUUID();
        UUID donor = UUID.randomUUID();
        when(units.existsForDonation(donation, Component.WHOLE_BLOOD)).thenReturn(false);

        BloodUnit unit = service.registerFromDonation(donation, donor, BANK, NOW).orElseThrow();

        assertThat(unit.status()).isEqualTo(UnitStatus.QUARANTINE);
        assertThat(unit.component()).isEqualTo(Component.WHOLE_BLOOD);
        assertThat(unit.donationId()).isEqualTo(donation);
        assertThat(unit.bankId()).isEqualTo(BANK);
        assertThat(unit.bloodType()).isNull();
        verify(events).unitRegistered(unit);
    }

    @Test
    void aDonationThatAlreadyHasItsUnitCreatesNothing() {
        UUID donation = UUID.randomUUID();
        when(units.existsForDonation(donation, Component.WHOLE_BLOOD)).thenReturn(true);

        assertThat(service.registerFromDonation(donation, UUID.randomUUID(), BANK, NOW)).isEmpty();

        verify(units, never()).insert(any());
        verifyNoInteractions(events);
    }

    // --- release ------------------------------------------------------------------------------------------------

    @Test
    void releasingAUnitMakesItAvailableAnnouncesItAndEvaluatesItsStock() {
        BloodUnit unit = locked(unit(UnitStatus.QUARANTINE, null, null, 5));

        BloodUnit saved = service.release(unit.id(), 3, BloodType.A_POS, FRIDGE);

        assertThat(saved.status()).isEqualTo(UnitStatus.AVAILABLE);
        assertThat(saved.version()).isEqualTo(4);
        verify(events).unitAvailable(saved);
        verify(stock).evaluate(List.of(KEY));
    }

    @Test
    void aWriteWithAnOldVersionIsRefusedBeforeAnythingChanges() {
        BloodUnit unit = locked(unit(UnitStatus.QUARANTINE, null, null, 5));

        assertThatThrownBy(() -> service.release(unit.id(), 2, BloodType.A_POS, null))
                .isInstanceOf(StaleUnitVersionException.class);
        assertThatThrownBy(() -> service.changeState(unit.id(), 2, UnitStatus.DISCARDED, DiscardReason.DAMAGED, null))
                .isInstanceOf(StaleUnitVersionException.class);

        verify(units, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void anUnknownUnitIsNotFound() {
        UUID id = UUID.randomUUID();
        when(units.findByIdForUpdate(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.release(id, 0, BloodType.A_POS, null))
                .isInstanceOf(UnitNotFoundException.class);
    }

    @Test
    void anInvalidTransitionIsADomainErrorAndNothingIsSaved() {
        BloodUnit unit = locked(unit(UnitStatus.AVAILABLE, BloodType.A_POS, null, 5));

        assertThatThrownBy(() -> service.release(unit.id(), 3, null, null))
                .isInstanceOf(InvalidUnitTransitionException.class);
        verify(units, never()).save(any());
    }

    // --- manual state change ------------------------------------------------------------------------------------

    @Test
    void staffCanQuarantineAnAvailableUnit() {
        BloodUnit unit = locked(unit(UnitStatus.AVAILABLE, BloodType.A_POS, null, 5));

        BloodUnit saved = service.changeState(unit.id(), 3, UnitStatus.QUARANTINE, null, null);

        assertThat(saved.status()).isEqualTo(UnitStatus.QUARANTINE);
        verify(events).unitBlocked(saved, BlockCause.MANUAL, null, null);
        verify(stock).evaluate(List.of(KEY));
        verifyNoInteractions(reservations);
    }

    @Test
    void aDiscardNeedsAReasonAPersonMayGive() {
        BloodUnit unit = locked(unit(UnitStatus.AVAILABLE, BloodType.A_POS, null, 5));

        for (DiscardReason reason : new DiscardReason[] {null, DiscardReason.EXPIRED}) {
            assertThatThrownBy(() -> service.changeState(unit.id(), 3, UnitStatus.DISCARDED, reason, "note"))
                    .isInstanceOfSatisfying(UnitRuleException.class,
                            e -> assertThat(e.rule()).isEqualTo(UnitRuleException.Rule.DISCARD_REASON_REQUIRED));
        }
        verify(units, never()).save(any());
    }

    @Test
    void aDiscardWithAReasonStoresItAndAnnouncesIt() {
        BloodUnit unit = locked(unit(UnitStatus.QUARANTINE, null, null, 5));

        BloodUnit saved = service.changeState(unit.id(), 3, UnitStatus.DISCARDED, DiscardReason.FAILED_SCREENING,
                "second sample");

        assertThat(saved.status()).isEqualTo(UnitStatus.DISCARDED);
        assertThat(saved.discardReason()).isEqualTo(DiscardReason.FAILED_SCREENING);
        assertThat(saved.discardNote()).isEqualTo("second sample");
        verify(events).unitDiscarded(saved, null, null);
        // An untyped unit is in no stock.
        verifyNoInteractions(stock);
    }

    @Test
    void onlyQuarantineAndDiscardedCanBeSetByStaff() {
        BloodUnit unit = locked(unit(UnitStatus.QUARANTINE, BloodType.A_POS, null, 5));

        for (UnitStatus target : EnumSet.complementOf(EnumSet.of(UnitStatus.QUARANTINE, UnitStatus.DISCARDED))) {
            assertThatThrownBy(() -> service.changeState(unit.id(), 3, target, null, null))
                    .isInstanceOfSatisfying(UnitRuleException.class,
                            e -> assertThat(e.rule()).isEqualTo(UnitRuleException.Rule.STATE_NOT_SETTABLE));
        }
    }

    @Test
    void blockingAReservedUnitReleasesTheRestOfItsReservation() {
        UUID reservation = UUID.randomUUID();
        BloodUnit unit = locked(unit(UnitStatus.RESERVED, BloodType.A_POS, reservation, 5));

        BloodUnit saved = service.changeState(unit.id(), 3, UnitStatus.QUARANTINE, null, null);

        verify(events).unitBlocked(saved, BlockCause.MANUAL, null, reservation);
        verify(reservations).releaseBecauseUnitBlocked(reservation);
    }

    @Test
    void discardingAUnitInTransitLeavesItsDispatchedReservationAlone() {
        UUID reservation = UUID.randomUUID();
        BloodUnit unit = locked(unit(UnitStatus.IN_TRANSIT, BloodType.A_POS, reservation, 5));

        service.changeState(unit.id(), 3, UnitStatus.DISCARDED, DiscardReason.DAMAGED, null);

        verify(events).unitDiscarded(any(), isNull(), eq(reservation));
        verifyNoInteractions(reservations);
    }

    // --- cold chain ---------------------------------------------------------------------------------------------

    @Test
    void anExcursionQuarantinesTheAvailableAndReservedUnitsOfTheFridge() {
        UUID excursion = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        BloodUnit free = unit(UnitStatus.AVAILABLE, BloodType.A_POS, null, 5);
        BloodUnit held = unit(UnitStatus.RESERVED, BloodType.A_POS, reservation, 5);
        when(units.lockInFridge(FRIDGE, EnumSet.of(UnitStatus.AVAILABLE, UnitStatus.RESERVED)))
                .thenReturn(List.of(free, held));

        assertThat(service.blockFridge(FRIDGE, excursion)).isEqualTo(2);

        assertThat(List.of(free, held)).allMatch(unit -> unit.status() == UnitStatus.QUARANTINE);
        verify(events).unitBlocked(any(), eq(BlockCause.COLD_CHAIN_EXCURSION), eq(excursion), isNull());
        verify(events).unitBlocked(any(), eq(BlockCause.COLD_CHAIN_EXCURSION), eq(excursion), eq(reservation));
        verify(reservations).releaseBecauseUnitBlocked(reservation);
        verify(stock).evaluate(Set.of(KEY));
    }

    @Test
    void whenConfiguredSoAnExcursionDiscardsTheUnits() {
        UUID excursion = UUID.randomUUID();
        BloodUnit free = unit(UnitStatus.AVAILABLE, BloodType.A_POS, null, 5);
        when(units.lockInFridge(any(), any())).thenReturn(List.of(free));

        service(ColdChainAction.DISCARD).blockFridge(FRIDGE, excursion);

        assertThat(free.status()).isEqualTo(UnitStatus.DISCARDED);
        assertThat(free.discardReason()).isEqualTo(DiscardReason.COLD_CHAIN_BREACH);
        verify(events).unitDiscarded(any(), eq(excursion), isNull());
        verify(events, never()).unitBlocked(any(), any(), any(), any());
    }

    @Test
    void anExcursionOfAFridgeWithoutUnitsChangesNothing() {
        when(units.lockInFridge(any(), any())).thenReturn(List.of());

        assertThat(service.blockFridge(FRIDGE, UUID.randomUUID())).isZero();

        verifyNoInteractions(events, reservations);
    }

    // --- expiry -------------------------------------------------------------------------------------------------

    @Test
    void theExpiryBatchDiscardsExpiredUnitsAndEvaluatesOnlyTheStocksThatLostAnAvailableUnit() {
        BloodUnit available = unit(UnitStatus.AVAILABLE, BloodType.A_POS, null, -1);
        BloodUnit quarantined = unit(UnitStatus.QUARANTINE, null, null, -2);
        when(units.lockExpired(NOW, 100)).thenReturn(List.of(available, quarantined));

        assertThat(service.expireBatch()).isEqualTo(2);

        ArgumentCaptor<BloodUnit> expired = ArgumentCaptor.forClass(BloodUnit.class);
        verify(events, org.mockito.Mockito.times(2)).unitExpired(expired.capture());
        assertThat(expired.getAllValues()).allSatisfy(unit -> {
            assertThat(unit.status()).isEqualTo(UnitStatus.DISCARDED);
            assertThat(unit.discardReason()).isEqualTo(DiscardReason.EXPIRED);
        });
        verify(stock).evaluate(List.of(KEY));
    }
}
