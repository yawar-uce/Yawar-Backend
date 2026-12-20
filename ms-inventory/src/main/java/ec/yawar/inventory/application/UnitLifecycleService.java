package ec.yawar.inventory.application;

import ec.yawar.inventory.application.InventorySettings.ColdChainAction;
import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.BloodUnitRepository.StaleUnitVersionException;
import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.application.port.out.InventoryEvents.BlockCause;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.UnitRuleException;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The life of a unit outside the saga: it is registered from a recorded donation, released by logistics staff, blocked
 * or discarded by staff or by a cold-chain excursion, and discarded by the expiry job. Each method is one local
 * transaction: the unit, the outbox rows and the stock alert change together (P4).
 *
 * <p>The rules themselves are in {@link BloodUnit}; this class finds the units, applies one method of the aggregate,
 * stores the result and announces it. A unit that belonged to a reservation when it is blocked or discarded takes the
 * reservation with it: the remaining units are released (a reservation holds all its units or none).
 */
@Service
public class UnitLifecycleService {

    private final BloodUnitRepository units;
    private final InventoryEvents events;
    private final ReservationService reservations;
    private final StockMonitor stock;
    private final InventorySettings settings;
    private final Clock clock;

    public UnitLifecycleService(BloodUnitRepository units, InventoryEvents events, ReservationService reservations,
            StockMonitor stock, InventorySettings settings, Clock clock) {
        this.units = units;
        this.events = events;
        this.reservations = reservations;
        this.stock = stock;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * A donation was recorded: one WHOLE_BLOOD unit in QUARANTINE, held by the donation point. A donation that
     * already has its unit changes nothing (the event was sent again with another id).
     *
     * @return the new unit, or empty when it existed
     */
    @Transactional
    public Optional<BloodUnit> registerFromDonation(UUID donationId, UUID donorId, UUID pointId, Instant donatedAt) {
        if (units.existsForDonation(donationId, Component.WHOLE_BLOOD)) {
            return Optional.empty();
        }
        BloodUnit unit = units.insert(BloodUnit.collect(UUID.randomUUID(), donationId, donorId,
                Component.WHOLE_BLOOD, donatedAt, pointId));
        events.unitRegistered(unit);
        return Optional.of(unit);
    }

    /**
     * QUARANTINE → AVAILABLE with the confirmed blood type (logistics).
     *
     * @param expectedVersion the version the client read (If-Match)
     * @throws UnitNotFoundException no such unit
     * @throws StaleUnitVersionException the unit changed since it was read
     */
    @Transactional
    public BloodUnit release(UUID unitId, long expectedVersion, BloodType bloodType, UUID fridgeId) {
        BloodUnit unit = lockAtVersion(unitId, expectedVersion);
        unit.release(bloodType, fridgeId, clock.instant());
        BloodUnit saved = units.save(unit);
        events.unitAvailable(saved);
        StockKey.of(saved).ifPresent(key -> stock.evaluate(List.of(key)));
        return saved;
    }

    /**
     * The state change staff may ask for (PATCH /units/{id}/state): QUARANTINE (block a unit) or DISCARDED (always
     * with a reason a person may give). Every other state belongs to release or to the saga.
     *
     * @throws UnitRuleException the target is not one staff may set, or a discard has no valid reason
     */
    @Transactional
    public BloodUnit changeState(UUID unitId, long expectedVersion, UnitStatus target, DiscardReason reason,
            String note) {
        BloodUnit unit = lockAtVersion(unitId, expectedVersion);
        UUID formerReservation = unit.reservationId();
        // Only a RESERVED unit takes its reservation with it; one that already left (IN_TRANSIT) was dispatched.
        boolean heldByOpenReservation = unit.status() == UnitStatus.RESERVED;
        Optional<StockKey> key = StockKey.of(unit);
        BloodUnit saved;
        switch (target) {
            case QUARANTINE -> {
                unit.quarantineByStaff(note);
                saved = units.save(unit);
                events.unitBlocked(saved, BlockCause.MANUAL, null, formerReservation);
            }
            case DISCARDED -> {
                if (reason == null || !reason.manual()) {
                    throw new UnitRuleException(UnitRuleException.Rule.DISCARD_REASON_REQUIRED);
                }
                unit.discard(reason, note);
                saved = units.save(unit);
                events.unitDiscarded(saved, null, formerReservation);
            }
            default -> throw new UnitRuleException(UnitRuleException.Rule.STATE_NOT_SETTABLE);
        }
        if (heldByOpenReservation && formerReservation != null) {
            reservations.releaseBecauseUnitBlocked(formerReservation);
        }
        key.ifPresent(k -> stock.evaluate(List.of(k)));
        return saved;
    }

    /**
     * An excursion of a fridge exceeded the allowed time (HU-15): every AVAILABLE or RESERVED unit kept in it is
     * quarantined, or discarded when the service is configured so. Running it again finds nothing left to change.
     *
     * @return how many units changed
     */
    @Transactional
    public int blockFridge(UUID fridgeId, UUID excursionId) {
        List<BloodUnit> affected = units.lockInFridge(fridgeId, EnumSet.of(UnitStatus.AVAILABLE, UnitStatus.RESERVED));
        Set<StockKey> touched = new LinkedHashSet<>();
        Set<UUID> brokenReservations = new LinkedHashSet<>();
        for (BloodUnit unit : affected) {
            UUID formerReservation = unit.reservationId();
            StockKey.of(unit).ifPresent(touched::add);
            if (settings.coldChainAction() == ColdChainAction.DISCARD) {
                unit.discardForExcursion(excursionId);
                events.unitDiscarded(units.save(unit), excursionId, formerReservation);
            } else {
                unit.quarantineForExcursion(excursionId);
                events.unitBlocked(units.save(unit), BlockCause.COLD_CHAIN_EXCURSION, excursionId, formerReservation);
            }
            if (formerReservation != null) {
                brokenReservations.add(formerReservation);
            }
        }
        brokenReservations.forEach(reservations::releaseBecauseUnitBlocked);
        stock.evaluate(touched);
        return affected.size();
    }

    /**
     * One batch of the expiry job (RF-21): QUARANTINE and AVAILABLE units past their expiry become DISCARDED with
     * reason EXPIRED. RESERVED units are left to the reservation's time to live, which frees them first.
     *
     * @return how many units expired in this batch
     */
    @Transactional
    public int expireBatch() {
        Instant now = clock.instant();
        List<BloodUnit> expired = units.lockExpired(now, settings.batchSize());
        List<StockKey> touched = new ArrayList<>();
        for (BloodUnit unit : expired) {
            boolean wasAvailable = unit.status() == UnitStatus.AVAILABLE;
            unit.expire(now);
            BloodUnit saved = units.save(unit);
            events.unitExpired(saved);
            if (wasAvailable) {
                StockKey.of(saved).ifPresent(touched::add);
            }
        }
        stock.evaluate(touched);
        return expired.size();
    }

    private BloodUnit lockAtVersion(UUID unitId, long expectedVersion) {
        BloodUnit unit = units.findByIdForUpdate(unitId).orElseThrow(UnitNotFoundException::new);
        if (unit.version() != expectedVersion) {
            throw new StaleUnitVersionException();
        }
        return unit;
    }

    public static class UnitNotFoundException extends RuntimeException {

        public static final String ERROR_CODE = "unit-not-found";

        public UnitNotFoundException() {
            super(ERROR_CODE);
        }
    }
}
