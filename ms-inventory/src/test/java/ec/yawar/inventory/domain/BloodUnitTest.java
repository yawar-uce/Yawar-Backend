package ec.yawar.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The blood unit aggregate: its state machine and the rules each transition applies (RN-06, HU-20). */
class BloodUnitTest {

    private static final Instant COLLECTED = Instant.parse("2090-03-01T15:00:00Z");
    private static final Instant NOW = COLLECTED.plus(Duration.ofDays(2));
    private static final UUID BANK = UUID.randomUUID();
    private static final UUID FRIDGE = UUID.randomUUID();
    private static final UUID RESERVATION = UUID.randomUUID();

    private static BloodUnit collected() {
        return BloodUnit.collect(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Component.WHOLE_BLOOD,
                COLLECTED, BANK);
    }

    private static BloodUnit available() {
        BloodUnit unit = collected();
        unit.release(BloodType.O_POS, FRIDGE, NOW);
        return unit;
    }

    private static BloodUnit reserved() {
        BloodUnit unit = available();
        unit.reserve(RESERVATION, NOW);
        return unit;
    }

    private static BloodUnit inTransit() {
        BloodUnit unit = reserved();
        unit.dispatch(NOW);
        return unit;
    }

    /** A unit in the given status, reached through the aggregate's own methods. */
    private static BloodUnit in(UnitStatus status) {
        return switch (status) {
            case QUARANTINE -> collected();
            case AVAILABLE -> available();
            case RESERVED -> reserved();
            case IN_TRANSIT -> inTransit();
            case DELIVERED -> {
                BloodUnit unit = inTransit();
                unit.deliver();
                yield unit;
            }
            case DISCARDED -> {
                BloodUnit unit = collected();
                unit.discard(DiscardReason.DAMAGED, null);
                yield unit;
            }
        };
    }

    // --- creation -----------------------------------------------------------------------------------------------

    @Test
    void aCollectedUnitStartsInQuarantineWithoutBloodTypeAndWithTheExpiryOfItsComponent() {
        BloodUnit unit = collected();

        assertThat(unit.status()).isEqualTo(UnitStatus.QUARANTINE);
        assertThat(unit.bloodType()).isNull();
        assertThat(unit.expiresAt()).isEqualTo(COLLECTED.plus(Component.WHOLE_BLOOD.shelfLife()));
        assertThat(unit.version()).isZero();
        assertThat(unit.reservationId()).isNull();
    }

    @ParameterizedTest
    @EnumSource(Component.class)
    void theExpiryDependsOnTheComponent(Component component) {
        BloodUnit unit = BloodUnit.collect(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), component,
                COLLECTED, BANK);

        assertThat(unit.expiresAt()).isEqualTo(component.expiresAt(COLLECTED));
        assertThat(unit.expiresAt()).isAfter(COLLECTED);
    }

    // --- the happy path -----------------------------------------------------------------------------------------

    @Test
    void aUnitGoesFromQuarantineToDeliveredThroughEveryState() {
        BloodUnit unit = collected();

        unit.release(BloodType.A_NEG, FRIDGE, NOW);
        assertThat(unit.status()).isEqualTo(UnitStatus.AVAILABLE);
        assertThat(unit.bloodType()).isEqualTo(BloodType.A_NEG);
        assertThat(unit.fridgeId()).isEqualTo(FRIDGE);

        unit.reserve(RESERVATION, NOW);
        assertThat(unit.status()).isEqualTo(UnitStatus.RESERVED);
        assertThat(unit.reservationId()).isEqualTo(RESERVATION);

        unit.dispatch(NOW);
        assertThat(unit.status()).isEqualTo(UnitStatus.IN_TRANSIT);

        unit.deliver();
        assertThat(unit.status()).isEqualTo(UnitStatus.DELIVERED);
        assertThat(unit.reservationId()).isEqualTo(RESERVATION);
        assertThat(unit.status().isFinal()).isTrue();
    }

    @Test
    void releasingAReservationMakesTheUnitAvailableAgain() {
        BloodUnit unit = reserved();

        unit.releaseReservation();

        assertThat(unit.status()).isEqualTo(UnitStatus.AVAILABLE);
        assertThat(unit.reservationId()).isNull();
    }

    // --- the state machine --------------------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(UnitStatus.class)
    void releaseIsOnlyPossibleFromQuarantine(UnitStatus from) {
        BloodUnit unit = in(from);
        if (from == UnitStatus.QUARANTINE) {
            unit.release(BloodType.B_POS, null, NOW);
            assertThat(unit.status()).isEqualTo(UnitStatus.AVAILABLE);
        } else {
            assertInvalid(() -> unit.release(BloodType.B_POS, null, NOW), from, UnitStatus.AVAILABLE);
        }
    }

    /**
     * Regression: RESERVED → AVAILABLE exists in the transition table, but it belongs to
     * {@link BloodUnit#releaseReservation()}. A staff release that took it would leave an AVAILABLE unit still tied
     * to its reservation.
     */
    @ParameterizedTest
    @EnumSource(value = UnitStatus.class, names = {"RESERVED", "AVAILABLE"})
    void aStaffReleaseOfAReservedOrAvailableUnitIsRefusedAndLeavesTheUnitAsItWas(UnitStatus from) {
        BloodUnit unit = in(from);
        UUID heldBy = unit.reservationId();

        assertInvalid(() -> unit.release(BloodType.B_POS, null, NOW), from, UnitStatus.AVAILABLE);

        assertThat(unit.status()).isEqualTo(from);
        assertThat(unit.reservationId()).isEqualTo(heldBy);
        assertThat(unit.bloodType()).isEqualTo(BloodType.O_POS);
    }

    @Test
    void aStaffReleaseOfAUnitInQuarantineMakesItAvailable() {
        BloodUnit unit = in(UnitStatus.QUARANTINE);

        unit.release(BloodType.B_POS, FRIDGE, NOW);

        assertThat(unit.status()).isEqualTo(UnitStatus.AVAILABLE);
        assertThat(unit.bloodType()).isEqualTo(BloodType.B_POS);
        assertThat(unit.reservationId()).isNull();
    }

    @ParameterizedTest
    @EnumSource(UnitStatus.class)
    void reserveIsOnlyPossibleFromAvailable(UnitStatus from) {
        BloodUnit unit = in(from);
        if (from == UnitStatus.AVAILABLE) {
            unit.reserve(RESERVATION, NOW);
            assertThat(unit.status()).isEqualTo(UnitStatus.RESERVED);
        } else {
            assertInvalid(() -> unit.reserve(UUID.randomUUID(), NOW), from, UnitStatus.RESERVED);
        }
    }

    @ParameterizedTest
    @EnumSource(UnitStatus.class)
    void dispatchIsOnlyPossibleFromReserved(UnitStatus from) {
        BloodUnit unit = in(from);
        if (from == UnitStatus.RESERVED) {
            unit.dispatch(NOW);
            assertThat(unit.status()).isEqualTo(UnitStatus.IN_TRANSIT);
        } else {
            assertInvalid(() -> unit.dispatch(NOW), from, UnitStatus.IN_TRANSIT);
        }
    }

    @ParameterizedTest
    @EnumSource(UnitStatus.class)
    void deliverIsOnlyPossibleFromInTransit(UnitStatus from) {
        BloodUnit unit = in(from);
        if (from == UnitStatus.IN_TRANSIT) {
            unit.deliver();
            assertThat(unit.status()).isEqualTo(UnitStatus.DELIVERED);
        } else {
            assertInvalid(unit::deliver, from, UnitStatus.DELIVERED);
        }
    }

    @ParameterizedTest
    @EnumSource(UnitStatus.class)
    void quarantineIsOnlyPossibleFromAvailableOrReserved(UnitStatus from) {
        BloodUnit unit = in(from);
        if (EnumSet.of(UnitStatus.AVAILABLE, UnitStatus.RESERVED).contains(from)) {
            unit.quarantineByStaff(null);
            assertThat(unit.status()).isEqualTo(UnitStatus.QUARANTINE);
            assertThat(unit.reservationId()).isNull();
        } else {
            assertInvalid(() -> unit.quarantineByStaff(null), from, UnitStatus.QUARANTINE);
            assertInvalid(() -> unit.quarantineForExcursion(UUID.randomUUID()), from, UnitStatus.QUARANTINE);
        }
    }

    @ParameterizedTest
    @EnumSource(UnitStatus.class)
    void discardIsPossibleFromEveryStateThatIsNotFinal(UnitStatus from) {
        BloodUnit unit = in(from);
        if (from.isFinal()) {
            assertInvalid(() -> unit.discard(DiscardReason.DAMAGED, null), from, UnitStatus.DISCARDED);
        } else {
            unit.discard(DiscardReason.CONTAMINATED, "  bag leaking  ");
            assertThat(unit.status()).isEqualTo(UnitStatus.DISCARDED);
            assertThat(unit.discardReason()).isEqualTo(DiscardReason.CONTAMINATED);
            assertThat(unit.discardNote()).isEqualTo("bag leaking");
            assertThat(unit.reservationId()).isNull();
        }
    }

    @Test
    void releasingAReservationOfAUnitThatIsNotReservedIsADomainError() {
        assertInvalid(() -> available().releaseReservation(), UnitStatus.AVAILABLE, UnitStatus.AVAILABLE);
    }

    @Test
    void theTransitionTableIsExactlyTheDocumentedOne() {
        assertThat(UnitStatus.QUARANTINE.next()).isEqualTo(Set.of(UnitStatus.AVAILABLE, UnitStatus.DISCARDED));
        assertThat(UnitStatus.AVAILABLE.next())
                .isEqualTo(Set.of(UnitStatus.RESERVED, UnitStatus.QUARANTINE, UnitStatus.DISCARDED));
        assertThat(UnitStatus.RESERVED.next()).isEqualTo(Set.of(UnitStatus.AVAILABLE, UnitStatus.IN_TRANSIT,
                UnitStatus.QUARANTINE, UnitStatus.DISCARDED));
        assertThat(UnitStatus.IN_TRANSIT.next()).isEqualTo(Set.of(UnitStatus.DELIVERED, UnitStatus.DISCARDED));
        assertThat(UnitStatus.DELIVERED.next()).isEmpty();
        assertThat(UnitStatus.DISCARDED.next()).isEmpty();
    }

    // --- the changes a unit remembers for its history ---------------------------------------------------------------

    @Test
    void aNewUnitRemembersItsCreationAsAChangeWithoutOrigin() {
        assertThat(collected().pendingChanges())
                .containsExactly(new UnitStatusChange(null, UnitStatus.QUARANTINE, null, null));
    }

    @Test
    void everyChangeOfStateIsRememberedInOrderWithWhereItCameFrom() {
        BloodUnit unit = collected();
        unit.release(BloodType.O_POS, FRIDGE, NOW);
        unit.reserve(RESERVATION, NOW);
        unit.releaseReservation();
        unit.reserve(RESERVATION, NOW);
        unit.dispatch(NOW);
        unit.deliver();

        assertThat(unit.pendingChanges()).extracting(UnitStatusChange::from, UnitStatusChange::to).containsExactly(
                tuple(null, UnitStatus.QUARANTINE),
                tuple(UnitStatus.QUARANTINE, UnitStatus.AVAILABLE),
                tuple(UnitStatus.AVAILABLE, UnitStatus.RESERVED),
                tuple(UnitStatus.RESERVED, UnitStatus.AVAILABLE),
                tuple(UnitStatus.AVAILABLE, UnitStatus.RESERVED),
                tuple(UnitStatus.RESERVED, UnitStatus.IN_TRANSIT),
                tuple(UnitStatus.IN_TRANSIT, UnitStatus.DELIVERED));
        assertThat(unit.pendingChanges()).allSatisfy(change -> {
            assertThat(change.reason()).isNull();
            assertThat(change.note()).isNull();
        });
    }

    @Test
    void aDiscardIsRememberedWithItsReasonAndItsNoteAsStored() {
        BloodUnit unit = BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BloodType.O_POS,
                Component.RBC, COLLECTED, COLLECTED.plus(Duration.ofDays(42)), UnitStatus.RESERVED, BANK, FRIDGE,
                RESERVATION, null, null, 4);

        unit.discard(DiscardReason.CONTAMINATED, "  bag leaking  ");

        assertThat(unit.pendingChanges()).containsExactly(new UnitStatusChange(UnitStatus.RESERVED,
                UnitStatus.DISCARDED, DiscardReason.CONTAMINATED, "bag leaking"));
    }

    @Test
    void theExpiryIsRememberedAsADiscardWithReasonExpired() {
        BloodUnit unit = available();
        int before = unit.pendingChanges().size();

        unit.expire(COLLECTED.plus(Component.WHOLE_BLOOD.shelfLife()));

        assertThat(unit.pendingChanges()).hasSize(before + 1).last().isEqualTo(
                new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.DISCARDED, DiscardReason.EXPIRED, null));
    }

    @Test
    void aQuarantineByStaffIsRememberedAsManualWithItsNoteAsStored() {
        BloodUnit withNote = available();
        BloodUnit withoutNote = available();

        withNote.quarantineByStaff("  label unreadable  ");
        withoutNote.quarantineByStaff("   ");

        assertThat(withNote.pendingChanges()).last().isEqualTo(new UnitStatusChange(UnitStatus.AVAILABLE,
                UnitStatus.QUARANTINE, QuarantineReason.MANUAL, "label unreadable"));
        assertThat(withoutNote.pendingChanges()).last().isEqualTo(
                new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.QUARANTINE, QuarantineReason.MANUAL, null));
        assertThatThrownBy(() -> available().quarantineByStaff("x".repeat(BloodUnit.MAX_NOTE + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aChangeCausedByAnExcursionRemembersWhichOne() {
        UUID excursion = UUID.randomUUID();
        BloodUnit quarantined = available();
        BloodUnit discarded = available();

        quarantined.quarantineForExcursion(excursion);
        discarded.discardForExcursion(excursion);

        assertThat(quarantined.pendingChanges()).last().isEqualTo(new UnitStatusChange(UnitStatus.AVAILABLE,
                UnitStatus.QUARANTINE, QuarantineReason.COLD_CHAIN_EXCURSION, null, excursion));
        assertThat(discarded.pendingChanges()).last().isEqualTo(new UnitStatusChange(UnitStatus.AVAILABLE,
                UnitStatus.DISCARDED, DiscardReason.COLD_CHAIN_BREACH, null, excursion));
        assertThat(discarded.discardReason()).isEqualTo(DiscardReason.COLD_CHAIN_BREACH);
        assertThatThrownBy(() -> available().quarantineForExcursion(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aRefusedChangeIsNotRemembered() {
        BloodUnit unit = collected();

        assertInvalid(() -> unit.dispatch(NOW), UnitStatus.QUARANTINE, UnitStatus.IN_TRANSIT);
        assertRule(() -> unit.release(null, FRIDGE, NOW), UnitRuleException.Rule.BLOOD_TYPE_REQUIRED);
        assertRule(() -> unit.discard(null, "no reason"), UnitRuleException.Rule.DISCARD_REASON_REQUIRED);

        assertThat(unit.pendingChanges()).hasSize(1);
    }

    @Test
    void aStoredUnitHasNoPendingChangesAndTheListCannotBeChangedFromOutside() {
        BloodUnit unit = available();

        assertThat(unit.withVersion(1).pendingChanges()).isEmpty();
        assertThat(BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BloodType.O_POS,
                Component.RBC, COLLECTED, COLLECTED.plus(Duration.ofDays(42)), UnitStatus.AVAILABLE, BANK, null,
                null, null, null, 3).pendingChanges()).isEmpty();
        assertThatThrownBy(() -> unit.pendingChanges().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aChangeTakesOnlyTheReasonThatFitsIt() {
        UUID excursion = UUID.randomUUID();
        // A discard reason on a quarantine and the other way round.
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.QUARANTINE,
                DiscardReason.DAMAGED, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.DISCARDED,
                QuarantineReason.MANUAL, null)).isInstanceOf(IllegalArgumentException.class);
        // A discard and a unit that goes back to QUARANTINE always say why; the creation in QUARANTINE never does.
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.DISCARDED, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.QUARANTINE, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UnitStatusChange(null, UnitStatus.QUARANTINE, QuarantineReason.MANUAL, null))
                .isInstanceOf(IllegalArgumentException.class);
        // Every other change has no reason, and without a reason there is no note and no excursion.
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.RESERVED,
                QuarantineReason.MANUAL, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.RESERVED, null, "note"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UnitStatusChange(UnitStatus.AVAILABLE, UnitStatus.RESERVED, null, null,
                excursion)).isInstanceOf(IllegalArgumentException.class);
    }

    // --- rules --------------------------------------------------------------------------------------------------

    @Test
    void aUnitCannotBeReleasedWithoutABloodType() {
        BloodUnit unit = collected();

        assertRule(() -> unit.release(null, FRIDGE, NOW), UnitRuleException.Rule.BLOOD_TYPE_REQUIRED);
        assertThat(unit.status()).isEqualTo(UnitStatus.QUARANTINE);
    }

    @Test
    void aUnitQuarantinedAgainKeepsItsBloodTypeAndFridgeWhenReleasedWithoutThem() {
        BloodUnit unit = available();
        unit.quarantineByStaff(null);

        unit.release(null, null, NOW);

        assertThat(unit.status()).isEqualTo(UnitStatus.AVAILABLE);
        assertThat(unit.bloodType()).isEqualTo(BloodType.O_POS);
        assertThat(unit.fridgeId()).isEqualTo(FRIDGE);
    }

    @Test
    void anExpiredUnitIsNeitherReleasedNorReservedNorDispatched() {
        Instant afterExpiry = COLLECTED.plus(Component.WHOLE_BLOOD.shelfLife());

        assertRule(() -> collected().release(BloodType.O_POS, null, afterExpiry),
                UnitRuleException.Rule.UNIT_EXPIRED);
        assertRule(() -> available().reserve(RESERVATION, afterExpiry), UnitRuleException.Rule.UNIT_EXPIRED);
        assertRule(() -> reserved().dispatch(afterExpiry), UnitRuleException.Rule.UNIT_EXPIRED);
    }

    @Test
    void aUnitExpiresExactlyAtItsExpiryInstant() {
        BloodUnit unit = collected();

        assertThat(unit.isExpired(unit.expiresAt().minusMillis(1))).isFalse();
        assertThat(unit.isExpired(unit.expiresAt())).isTrue();
    }

    @Test
    void aDiscardNeedsAReason() {
        BloodUnit unit = available();

        assertRule(() -> unit.discard(null, "no reason"), UnitRuleException.Rule.DISCARD_REASON_REQUIRED);
        assertThat(unit.status()).isEqualTo(UnitStatus.AVAILABLE);
    }

    @Test
    void aBlankNoteIsStoredAsNoNoteAndALongOneIsRefused() {
        BloodUnit unit = available();
        unit.discard(DiscardReason.OTHER, "   ");
        assertThat(unit.discardNote()).isNull();

        assertThatThrownBy(() -> available().discard(DiscardReason.OTHER, "x".repeat(BloodUnit.MAX_NOTE + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theExpiryJobDiscardsAnExpiredUnitWithReasonExpired() {
        BloodUnit unit = available();

        unit.expire(unit.expiresAt());

        assertThat(unit.status()).isEqualTo(UnitStatus.DISCARDED);
        assertThat(unit.discardReason()).isEqualTo(DiscardReason.EXPIRED);
    }

    @Test
    void aUnitThatHasNotExpiredCannotBeExpired() {
        assertThatThrownBy(() -> available().expire(NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyExpiredIsNotAManualReason() {
        assertThat(DiscardReason.EXPIRED.manual()).isFalse();
        assertThat(EnumSet.complementOf(EnumSet.of(DiscardReason.EXPIRED))).allMatch(DiscardReason::manual);
    }

    @Test
    void withVersionKeepsTheStateAndChangesOnlyTheVersion() {
        BloodUnit unit = reserved().withVersion(7);

        assertThat(unit.version()).isEqualTo(7);
        assertThat(unit.status()).isEqualTo(UnitStatus.RESERVED);
        assertThat(unit.reservationId()).isEqualTo(RESERVATION);
    }

    @Test
    void theExpiryMustBeAfterTheCollection() {
        assertThatThrownBy(() -> BloodUnit.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null,
                Component.RBC, COLLECTED, COLLECTED, UnitStatus.QUARANTINE, BANK, null, null, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertInvalid(Runnable action, UnitStatus from, UnitStatus to) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(InvalidUnitTransitionException.class, e -> {
            assertThat(e.from()).isEqualTo(from);
            assertThat(e.to()).isEqualTo(to);
        });
    }

    private static void assertRule(Runnable action, UnitRuleException.Rule rule) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(UnitRuleException.class,
                e -> assertThat(e.rule()).isEqualTo(rule));
    }
}
