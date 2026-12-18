package ec.yawar.inventory.infrastructure.messaging;

import ec.yawar.inventory.application.StockKey;
import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.RejectionReason;
import ec.yawar.inventory.domain.Reservation.ReleaseReason;
import ec.yawar.inventory.domain.UnitStatus;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@link InventoryEvents} on the transactional outbox of yawar-platform: the rows are written in the caller's
 * transaction and the relay publishes them to {@code yawar.events} after commit, with publisher confirms and retries.
 * Nothing is sent to RabbitMQ from here. The payload records below ARE the contract documented in the README
 * ("Event contract"): additive changes only.
 *
 * <p>LOPDP: no payload carries the donor of a unit. A unit's blood type is product data; published next to a donor id
 * it would be health data of a person, so the two never travel together ({@code donationId} is the only link back,
 * and only ms-appointments can resolve it).
 *
 * <p>Delivery is at-least-once and unordered: consumers deduplicate by {@code eventId} and order the events of one
 * aggregate by {@code aggregateVersion}.
 */
@Component
class OutboxInventoryEvents implements InventoryEvents {

    static final String UNIT_REGISTERED = "inventory.unit.registered";
    static final String UNIT_AVAILABLE = "inventory.unit.available";
    static final String UNIT_BLOCKED = "inventory.unit.blocked";
    static final String UNIT_DISCARDED = "inventory.unit.discarded";
    static final String UNIT_EXPIRED = "inventory.unit.expired";
    static final String UNITS_RESERVED = "inventory.units.reserved";
    static final String RESERVATION_REJECTED = "inventory.reservation.rejected";
    static final String RESERVATION_RELEASED = "inventory.reservation.released";
    static final String DISPATCH_CONFIRMED = "inventory.dispatch.confirmed";
    static final String UNITS_DELIVERED = "inventory.units.delivered";
    static final String COMMAND_REJECTED = "inventory.command.rejected";
    static final String STOCK_CRITICAL = "inventory.stock.critical";

    private static final String UNIT = "unit";
    private static final String RESERVATION = "reservation";
    private static final String STOCK = "stock";

    private final Outbox outbox;

    OutboxInventoryEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    /** Payload of {@value #UNIT_REGISTERED}. */
    public record UnitRegistered(UUID unitId, UUID donationId, UUID bankId,
            ec.yawar.inventory.domain.Component component, Instant collectedAt, Instant expiresAt,
            UnitStatus status) {
    }

    /** Payload of {@value #UNIT_AVAILABLE}. */
    public record UnitAvailable(UUID unitId, UUID donationId, UUID bankId, BloodType bloodType,
            ec.yawar.inventory.domain.Component component, Instant expiresAt, UUID fridgeId) {
    }

    /** Payload of {@value #UNIT_BLOCKED}. {@code excursionId} and {@code reservationId} may be null. */
    public record UnitBlocked(UUID unitId, UUID bankId, BloodType bloodType,
            ec.yawar.inventory.domain.Component component, BlockCause cause, UUID fridgeId, UUID excursionId,
            UUID reservationId) {
    }

    /** Payload of {@value #UNIT_DISCARDED}. {@code bloodType}, {@code excursionId}, {@code reservationId} nullable. */
    public record UnitDiscarded(UUID unitId, UUID bankId, BloodType bloodType,
            ec.yawar.inventory.domain.Component component, DiscardReason reason, UUID excursionId,
            UUID reservationId) {
    }

    /** Payload of {@value #UNIT_EXPIRED}. {@code bloodType} is null for a unit that expired in quarantine untyped. */
    public record UnitExpired(UUID unitId, UUID bankId, BloodType bloodType,
            ec.yawar.inventory.domain.Component component, Instant expiresAt) {
    }

    /** One reserved unit, in FEFO order inside {@link UnitsReserved}. */
    public record ReservedUnit(UUID unitId, UUID bankId, Instant expiresAt, UUID fridgeId) {
    }

    /** Payload of {@value #UNITS_RESERVED}: the reservation was confirmed with exactly {@code quantity} units. */
    public record UnitsReserved(UUID reservationId, UUID requestId, BloodType bloodType,
            ec.yawar.inventory.domain.Component component, int quantity, Instant expiresAt,
            List<ReservedUnit> units) {
    }

    /** Payload of {@value #RESERVATION_REJECTED}. */
    public record ReservationRejected(UUID reservationId, UUID requestId, BloodType bloodType,
            ec.yawar.inventory.domain.Component component, int quantity, RejectionReason reason) {
    }

    /** Payload of {@value #RESERVATION_RELEASED}. */
    public record ReservationReleased(UUID reservationId, UUID requestId, ReleaseReason reason, List<UUID> unitIds) {
    }

    /** Payload of {@value #DISPATCH_CONFIRMED} and {@value #UNITS_DELIVERED}. */
    public record ReservationUnits(UUID reservationId, UUID requestId, List<UUID> unitIds) {
    }

    /** Payload of {@value #STOCK_CRITICAL}. */
    public record StockCritical(UUID bankId, BloodType bloodType, ec.yawar.inventory.domain.Component component,
            long available, int minimum) {
    }

    @Override
    public void unitRegistered(BloodUnit u) {
        unitEvent(UNIT_REGISTERED, u, new UnitRegistered(u.id(), u.donationId(), u.bankId(), u.component(),
                u.collectedAt(), u.expiresAt(), u.status()));
    }

    @Override
    public void unitAvailable(BloodUnit u) {
        unitEvent(UNIT_AVAILABLE, u, new UnitAvailable(u.id(), u.donationId(), u.bankId(), u.bloodType(),
                u.component(), u.expiresAt(), u.fridgeId()));
    }

    @Override
    public void unitBlocked(BloodUnit u, BlockCause cause, UUID excursionId, UUID formerReservationId) {
        unitEvent(UNIT_BLOCKED, u, new UnitBlocked(u.id(), u.bankId(), u.bloodType(), u.component(), cause,
                u.fridgeId(), excursionId, formerReservationId));
    }

    @Override
    public void unitDiscarded(BloodUnit u, UUID excursionId, UUID formerReservationId) {
        unitEvent(UNIT_DISCARDED, u, new UnitDiscarded(u.id(), u.bankId(), u.bloodType(), u.component(),
                u.discardReason(), excursionId, formerReservationId));
    }

    @Override
    public void unitExpired(BloodUnit u) {
        unitEvent(UNIT_EXPIRED, u, new UnitExpired(u.id(), u.bankId(), u.bloodType(), u.component(),
                u.expiresAt()));
    }

    @Override
    public void unitsReserved(Reservation r, List<BloodUnit> units) {
        List<ReservedUnit> reserved = units.stream()
                .map(u -> new ReservedUnit(u.id(), u.bankId(), u.expiresAt(), u.fridgeId())).toList();
        reservationEvent(UNITS_RESERVED, r, new UnitsReserved(r.id(), r.requestId(), r.bloodType(), r.component(),
                r.quantity(), r.expiresAt(), reserved));
    }

    @Override
    public void reservationRejected(Reservation r) {
        reservationEvent(RESERVATION_REJECTED, r, new ReservationRejected(r.id(), r.requestId(), r.bloodType(),
                r.component(), r.quantity(), r.rejectionReason()));
    }

    @Override
    public void reservationReleased(Reservation r, ReleaseReason reason, List<UUID> unitIds) {
        reservationEvent(RESERVATION_RELEASED, r,
                new ReservationReleased(r.id(), r.requestId(), reason, List.copyOf(unitIds)));
    }

    @Override
    public void dispatchConfirmed(Reservation r, List<UUID> unitIds) {
        reservationEvent(DISPATCH_CONFIRMED, r, new ReservationUnits(r.id(), r.requestId(), List.copyOf(unitIds)));
    }

    @Override
    public void unitsDelivered(Reservation r, List<UUID> unitIds) {
        reservationEvent(UNITS_DELIVERED, r, new ReservationUnits(r.id(), r.requestId(), List.copyOf(unitIds)));
    }

    @Override
    public void stockCritical(StockKey key, long available, int minimum, long alertVersion) {
        outbox.append(OutboxMessage.event(STOCK_CRITICAL, STOCK, key.aggregateId(), alertVersion,
                new StockCritical(key.bankId(), key.bloodType(), key.component(), available, minimum)));
    }

    @Override
    public void commandRejected(CommandRejected rejection, long reservationVersion) {
        // The record of the port is the payload: commandType, reservationId, requestId, reason, code.
        outbox.append(OutboxMessage.event(COMMAND_REJECTED, RESERVATION, rejection.reservationId().toString(),
                reservationVersion, rejection));
    }

    private void unitEvent(String type, BloodUnit unit, Object payload) {
        outbox.append(OutboxMessage.event(type, UNIT, unit.id().toString(), unit.version(), payload));
    }

    private void reservationEvent(String type, Reservation reservation, Object payload) {
        outbox.append(OutboxMessage.event(type, RESERVATION, reservation.id().toString(), reservation.version(),
                payload));
    }
}
