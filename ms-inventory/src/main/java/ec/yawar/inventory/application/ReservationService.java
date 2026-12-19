package ec.yawar.inventory.application;

import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.application.port.out.InventoryEvents.CommandRejected;
import ec.yawar.inventory.application.port.out.InventoryEvents.CommandRejection;
import ec.yawar.inventory.application.port.out.ReservationRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.InvalidUnitTransitionException;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.InvalidReservationStateException;
import ec.yawar.inventory.domain.Reservation.RejectionReason;
import ec.yawar.inventory.domain.Reservation.ReleaseReason;
import ec.yawar.inventory.domain.Reservation.Status;
import ec.yawar.inventory.domain.UnitRuleException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The inventory side of the dispatch saga of ms-distribution (YAW-DOC-07 §7.3.3): reserve, release, confirm dispatch
 * and confirm delivery. Each method is one local transaction that changes the units, the reservation and the outbox
 * together (P4); there is no network call inside.
 *
 * <p><b>Reserve is FEFO, concurrent and all or nothing.</b> The units are taken with
 * {@code SELECT … ORDER BY expires_at, id LIMIT :quantity FOR UPDATE SKIP LOCKED}: two reservations in parallel lock
 * different rows without waiting for each other, and the fixed order means no deadlock. With fewer rows than asked
 * for, nothing is changed and the reservation is stored as REJECTED. Units another reservation holds at that instant
 * count as taken, so a rejection can be pessimistic by a few milliseconds; the saga may ask again. The {@code version}
 * of every unit ({@code @Version}) is the second guard: a unit changed behind the lock's back fails the save and the
 * whole transaction.
 *
 * <p><b>Every command is idempotent by reservation id</b>: a repeat finds the stored reservation and changes nothing.
 * A release for an id never seen is remembered (tombstone), so that a reserve that arrives later is refused instead
 * of holding units for a saga that already gave up.
 *
 * <p><b>A command that breaks a business rule is answered, not dropped</b>: {@link #handle(SagaCommand)} catches the
 * rule's exception inside the transaction and writes {@code inventory.command.rejected} to the outbox, so the saga
 * compensates at once. That is only safe because nothing is written before the rule is checked: every method below
 * runs all its domain checks on the units and the reservation first and saves afterwards.
 */
@Service
public class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    /** What a reserve command asks for. {@code bankId} null = any site. */
    public record ReserveRequest(UUID reservationId, UUID requestId, UUID bankId, BloodType bloodType,
            Component component, int quantity) {

        public static final int MAX_QUANTITY = 50;

        public ReserveRequest {
            Objects.requireNonNull(reservationId, "reservationId");
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(bloodType, "bloodType");
            Objects.requireNonNull(component, "component");
            if (quantity < 1 || quantity > MAX_QUANTITY) {
                throw new IllegalArgumentException("quantity is between 1 and " + MAX_QUANTITY);
            }
        }
    }

    /** One command of the dispatch saga, as the consumer read it. */
    public record SagaCommand(Type type, UUID reservationId, ReserveRequest reserve) {

        /** The commands and their routing keys on {@code yawar.commands} (the {@code commandType} of a refusal). */
        public enum Type {
            RESERVE("inventory.reserve"),
            RELEASE("inventory.release"),
            DISPATCH("inventory.dispatch"),
            DELIVER("inventory.deliver");

            private final String routingKey;

            Type(String routingKey) {
                this.routingKey = routingKey;
            }

            public String routingKey() {
                return routingKey;
            }
        }

        public SagaCommand {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(reservationId, "reservationId");
            if ((type == Type.RESERVE) != (reserve != null)) {
                throw new IllegalArgumentException("only a reserve command carries a reserve request");
            }
        }

        public static SagaCommand reserve(ReserveRequest request) {
            return new SagaCommand(Type.RESERVE, request.reservationId(), request);
        }

        public static SagaCommand of(Type type, UUID reservationId) {
            return new SagaCommand(type, reservationId, null);
        }
    }

    private final BloodUnitRepository units;
    private final ReservationRepository reservations;
    private final InventoryEvents events;
    private final StockMonitor stock;
    private final InventorySettings settings;
    private final Clock clock;

    public ReservationService(BloodUnitRepository units, ReservationRepository reservations, InventoryEvents events,
            StockMonitor stock, InventorySettings settings, Clock clock) {
        this.units = units;
        this.reservations = reservations;
        this.events = events;
        this.stock = stock;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * Runs one saga command. A command that breaks a business rule changes nothing and is answered with
     * {@code inventory.command.rejected} in this same transaction; technical failures are not caught, so the message
     * is retried.
     *
     * @return the refusal that was announced, or empty when the command was carried out (or was a harmless repeat)
     */
    @Transactional
    public Optional<CommandRejected> handle(SagaCommand command) {
        try {
            switch (command.type()) {
                case RESERVE -> {
                    // The tombstone of an earlier release: the saga had given up, and is told so.
                    if (reserve(command.reserve()).isTombstone()) {
                        return Optional.of(reject(command, CommandRejection.RELEASED_BEFORE_RESERVED,
                                RELEASED_BEFORE_RESERVED_CODE));
                    }
                }
                case DISPATCH -> confirmDispatch(command.reservationId());
                case DELIVER -> confirmDelivery(command.reservationId());
                case RELEASE -> release(command.reservationId());
            }
            return Optional.empty();
        } catch (ReservationNotFoundException e) {
            return Optional.of(reject(command, CommandRejection.RESERVATION_NOT_FOUND,
                    ReservationNotFoundException.ERROR_CODE));
        } catch (InvalidReservationStateException e) {
            return Optional.of(reject(command, CommandRejection.INVALID_RESERVATION_STATE,
                    InvalidReservationStateException.ERROR_CODE));
        } catch (InvalidUnitTransitionException e) {
            return Optional.of(reject(command, CommandRejection.UNIT_NOT_ELIGIBLE,
                    InvalidUnitTransitionException.ERROR_CODE));
        } catch (UnitRuleException e) {
            return Optional.of(reject(command, CommandRejection.UNIT_NOT_ELIGIBLE, e.code()));
        }
    }

    /** Code of a reserve refused by a tombstone; the other codes are the ERROR_CODE of the rule that failed. */
    public static final String RELEASED_BEFORE_RESERVED_CODE = "released-before-reserved";

    /** Announces the refusal of a command. Nothing else may have been written in this transaction. */
    private CommandRejected reject(SagaCommand command, CommandRejection reason, String code) {
        Optional<Reservation> known = reservations.findByIdForUpdate(command.reservationId());
        // A reserve brings its request; for the other commands only the stored reservation knows it.
        UUID requestId = command.reserve() != null
                ? command.reserve().requestId()
                : known.map(Reservation::requestId).orElse(null);
        CommandRejected rejection = new CommandRejected(command.type().routingKey(), command.reservationId(),
                requestId, reason, code);
        events.commandRejected(rejection, known.map(Reservation::version).orElse(0L));
        log.info("Command {} for the reservation {} rejected: {}", rejection.commandType(), rejection.reservationId(),
                code);
        return rejection;
    }

    /** @return the reservation as decided now, or as it was stored by an earlier delivery of the same command */
    @Transactional
    public Reservation reserve(ReserveRequest request) {
        Optional<Reservation> known = reservations.findByIdForUpdate(request.reservationId());
        if (known.isPresent()) {
            log.info("Reservation {} already decided ({}): the repeated reserve changes nothing",
                    request.reservationId(), known.get().status());
            return known.get();
        }
        Instant now = clock.instant();
        List<BloodUnit> picked = units.lockAvailableFefo(request.bloodType(), request.component(), request.bankId(),
                request.quantity(), now);
        if (picked.size() < request.quantity()) {
            Reservation rejected = reservations.insert(Reservation.rejected(request.reservationId(),
                    request.requestId(), request.bankId(), request.bloodType(), request.component(),
                    request.quantity(), RejectionReason.INSUFFICIENT_STOCK));
            events.reservationRejected(rejected);
            return rejected;
        }
        // Every unit is checked before the first write, the reservation row included: a refusal half way must leave
        // nothing behind.
        for (BloodUnit unit : picked) {
            unit.reserve(request.reservationId(), now);
        }
        Reservation confirmed = reservations.insert(Reservation.confirmed(request.reservationId(),
                request.requestId(), request.bankId(), request.bloodType(), request.component(), request.quantity(),
                now.plus(settings.reservationTtl())));
        List<BloodUnit> reserved = new ArrayList<>(picked.size());
        List<StockKey> touched = new ArrayList<>(picked.size());
        for (BloodUnit unit : picked) {
            BloodUnit saved = units.save(unit);
            reserved.add(saved);
            StockKey.of(saved).ifPresent(touched::add);
        }
        events.unitsReserved(confirmed, reserved);
        stock.evaluate(touched);
        return confirmed;
    }

    /**
     * Releases a confirmed reservation at the request of ms-distribution. Idempotent: already released or rejected
     * changes nothing; an unknown id leaves a tombstone.
     *
     * @throws InvalidReservationStateException the units already left (DISPATCHED or DELIVERED)
     */
    @Transactional
    public void release(UUID reservationId) {
        Optional<Reservation> known = reservations.findByIdForUpdate(reservationId);
        if (known.isEmpty()) {
            reservations.insert(Reservation.tombstone(reservationId));
            log.info("Release of the unknown reservation {} remembered: a later reserve will be refused",
                    reservationId);
            return;
        }
        doRelease(known.get(), ReleaseReason.REQUESTED);
    }

    /** A unit of the reservation was quarantined or discarded: the rest go back to AVAILABLE (all or nothing). */
    @Transactional
    public void releaseBecauseUnitBlocked(UUID reservationId) {
        reservations.findByIdForUpdate(reservationId).ifPresent(r -> doRelease(r, ReleaseReason.UNIT_BLOCKED));
    }

    /** One batch of the time-to-live sweep; returns how many reservations it released. */
    @Transactional
    public int releaseExpired() {
        List<Reservation> expired = reservations.lockExpired(clock.instant(), settings.batchSize());
        for (Reservation reservation : expired) {
            doRelease(reservation, ReleaseReason.EXPIRED);
        }
        return expired.size();
    }

    private void doRelease(Reservation reservation, ReleaseReason reason) {
        switch (reservation.status()) {
            case RELEASED, REJECTED -> log.debug("Reservation {} is {}: nothing to release", reservation.id(),
                    reservation.status());
            case CONFIRMED -> {
                List<BloodUnit> held = units.lockByReservation(reservation.id());
                List<UUID> freed = new ArrayList<>(held.size());
                List<StockKey> touched = new ArrayList<>(held.size());
                // Every unit is checked before the first one is written: a refusal half way must leave nothing behind.
                for (BloodUnit unit : held) {
                    unit.releaseReservation();
                }
                for (BloodUnit unit : held) {
                    BloodUnit saved = units.save(unit);
                    freed.add(saved.id());
                    StockKey.of(saved).ifPresent(touched::add);
                }
                Reservation released = reservations.save(reservation.release());
                events.reservationReleased(released, reason, freed);
                stock.evaluate(touched);
            }
            default -> throw new InvalidReservationStateException(reservation.status(), Status.RELEASED);
        }
    }

    /**
     * RESERVED → IN_TRANSIT for every unit of the reservation. Idempotent once dispatched.
     *
     * @throws ReservationNotFoundException no such reservation
     * @throws InvalidReservationStateException the reservation is rejected or released
     */
    @Transactional
    public void confirmDispatch(UUID reservationId) {
        Reservation reservation = reservations.findByIdForUpdate(reservationId)
                .orElseThrow(ReservationNotFoundException::new);
        if (reservation.status() == Status.DISPATCHED || reservation.status() == Status.DELIVERED) {
            return;
        }
        Reservation dispatched = reservation.dispatch();
        Instant now = clock.instant();
        List<BloodUnit> held = units.lockByReservation(reservationId);
        if (held.size() != reservation.quantity()) {
            // Cannot happen while a blocked unit releases its reservation; refuse rather than ship a short order.
            throw new InvalidReservationStateException(reservation.status(), Status.DISPATCHED);
        }
        // Every unit is checked before the first one is written: a refusal half way must leave nothing behind.
        for (BloodUnit unit : held) {
            unit.dispatch(now);
        }
        List<UUID> ids = new ArrayList<>(held.size());
        for (BloodUnit unit : held) {
            ids.add(units.save(unit).id());
        }
        events.dispatchConfirmed(reservations.save(dispatched), ids);
    }

    /**
     * IN_TRANSIT → DELIVERED for every unit of the reservation. Idempotent once delivered.
     *
     * @throws ReservationNotFoundException no such reservation
     * @throws InvalidReservationStateException the reservation was not dispatched
     */
    @Transactional
    public void confirmDelivery(UUID reservationId) {
        Reservation reservation = reservations.findByIdForUpdate(reservationId)
                .orElseThrow(ReservationNotFoundException::new);
        if (reservation.status() == Status.DELIVERED) {
            return;
        }
        Reservation delivered = reservation.deliver();
        List<BloodUnit> held = units.lockByReservation(reservationId);
        // Every unit is checked before the first one is written: a refusal half way must leave nothing behind.
        for (BloodUnit unit : held) {
            unit.deliver();
        }
        List<UUID> ids = new ArrayList<>(held.size());
        for (BloodUnit unit : held) {
            ids.add(units.save(unit).id());
        }
        events.unitsDelivered(reservations.save(delivered), ids);
    }

    /** A dispatch or delivery names a reservation this service never stored. */
    public static class ReservationNotFoundException extends RuntimeException {

        public static final String ERROR_CODE = "reservation-not-found";

        public ReservationNotFoundException() {
            super(ERROR_CODE);
        }
    }
}
