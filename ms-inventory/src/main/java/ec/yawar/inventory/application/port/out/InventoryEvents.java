package ec.yawar.inventory.application.port.out;

import ec.yawar.inventory.application.StockKey;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Reservation;
import ec.yawar.inventory.domain.Reservation.ReleaseReason;
import java.util.List;
import java.util.UUID;

/**
 * Announces what happened in the inventory. Every method must run inside the transaction that made the change, so the
 * change and its event commit or roll back together (transactional outbox, P4). The events carry identifiers and
 * product data only: never the donor of a unit (README, "Event contract").
 */
public interface InventoryEvents {

    /** Why a unit was blocked (moved to QUARANTINE after it had been released). */
    enum BlockCause { COLD_CHAIN_EXCURSION, MANUAL }

    /** A unit was created in QUARANTINE from a recorded donation. */
    void unitRegistered(BloodUnit unit);

    /** A unit became AVAILABLE (released from quarantine). */
    void unitAvailable(BloodUnit unit);

    /**
     * A unit went back to QUARANTINE.
     *
     * @param excursionId         the cold-chain excursion that caused it, or null
     * @param formerReservationId the reservation that lost the unit, or null
     */
    void unitBlocked(BloodUnit unit, BlockCause cause, UUID excursionId, UUID formerReservationId);

    /** A unit was discarded by staff or by an excursion (not by expiry: that is {@link #unitExpired}). */
    void unitDiscarded(BloodUnit unit, UUID excursionId, UUID formerReservationId);

    /** A unit reached its expiry and was discarded by the job. */
    void unitExpired(BloodUnit unit);

    /** A reservation was confirmed with exactly its quantity, in FEFO order. */
    void unitsReserved(Reservation reservation, List<BloodUnit> units);

    /** A reservation was refused; no unit was touched. */
    void reservationRejected(Reservation reservation);

    /** A confirmed reservation was released and its units are AVAILABLE again. */
    void reservationReleased(Reservation reservation, ReleaseReason reason, List<UUID> unitIds);

    /** The units of a reservation left for the hospital (IN_TRANSIT). */
    void dispatchConfirmed(Reservation reservation, List<UUID> unitIds);

    /** The units of a reservation were received by the hospital (DELIVERED). */
    void unitsDelivered(Reservation reservation, List<UUID> unitIds);

    /**
     * A saga command broke a business rule and changed nothing: the saga is told at once, so it can compensate
     * without waiting for its own timeout.
     *
     * @param reservationVersion version of the stored reservation the command named, 0 when there is none
     */
    void commandRejected(CommandRejected rejection, long reservationVersion);

    /** Why a saga command was refused. Part of the event contract. */
    enum CommandRejection {
        /** The command names a reservation this service never stored. */
        RESERVATION_NOT_FOUND,
        /** The reservation is not in the state the command needs. */
        INVALID_RESERVATION_STATE,
        /** A reserve for an id whose release had already arrived: the saga had given up. */
        RELEASED_BEFORE_RESERVED,
        /** A unit of the reservation cannot make the move the command asks for. */
        UNIT_NOT_ELIGIBLE
    }

    /**
     * The refusal of one command.
     *
     * @param commandType   routing key of the command, e.g. {@code inventory.dispatch}
     * @param reservationId the reservation the command named
     * @param requestId     the hospital request, when the command or the stored reservation tells it; else null
     * @param reason        the stable reason
     * @param code          the error code of the rule that failed, e.g. {@code reservation-not-found}
     */
    record CommandRejected(String commandType, UUID reservationId, UUID requestId, CommandRejection reason,
            String code) {
    }

    /** The stock of a key fell below its minimum. Published once per shortage. */
    void stockCritical(StockKey key, long available, int minimum, long alertVersion);
}
