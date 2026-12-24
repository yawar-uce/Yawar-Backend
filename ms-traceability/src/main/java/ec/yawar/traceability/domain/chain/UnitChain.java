package ec.yawar.traceability.domain.chain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Everything the ledger knows about one unit ({@code docs/openapi/ms-traceability.yaml}, UnitChain). */
public record UnitChain(UUID unitId, String component, String bloodType, State state, String stateReason, UUID bankId,
        UUID fridgeId, Instant collectedAt, Instant expiresAt, Set<MissingLink> missingLinks, Donation donation,
        List<Excursion> excursions, List<Reservation> reservations, Destination destination,
        List<ChainEvent> timeline, Instant lastEventAt) {

    public enum State { QUARANTINE, AVAILABLE, RESERVED, IN_TRANSIT, DELIVERED, DISCARDED, UNKNOWN }

    /** A link without its event. */
    public enum MissingLink { DONATION, REGISTRATION, RESERVATION, REQUEST, DISPATCH, EXCURSION }

    public enum ReservationStatus { RESERVED, DISPATCHED, DELIVERED, RELEASED, UNKNOWN }

    /** Only {@code donationId} is known until the event of the donation arrives. */
    public record Donation(UUID donationId, UUID donorId, UUID appointmentId, UUID pointId, Instant donatedAt) {
    }

    /** @param affectedUnit it blocked or discarded the unit */
    public record Excursion(UUID excursionId, UUID fridgeId, String fridgeLabel, Instant startedAt, Instant endedAt,
            Boolean exceededAllowedTime, BigDecimal minTemperature, BigDecimal maxTemperature, boolean affectedUnit,
            Boolean demo) {
    }

    public record Reservation(UUID reservationId, UUID requestId, String hospitalCode, ReservationStatus status,
            Instant reservedAt, Instant dispatchedAt, Instant deliveredAt, Instant releasedAt, String releaseReason) {
    }

    public record Destination(String hospitalCode, UUID requestId, UUID reservationId, Instant dispatchedAt,
            Instant deliveredAt) {
    }

    /**
     * The chain of a unit from any set of events that holds the ones about it. The result does not depend on the order
     * of the events, and events about other units are ignored.
     */
    public static UnitChain of(UUID unitId, Collection<ChainEvent> events) {
        return new UnitChain(unitId, null, null, State.UNKNOWN, null, null, null, null, null, Set.of(), null,
                List.of(), List.of(), null, List.of(), null);   // red: not implemented yet
    }

    public boolean complete() {
        return missingLinks.isEmpty();
    }

    /** What the chain is tied to: the events about these refs belong to it as well. */
    public Set<Ref> links() {
        return Set.of();   // red: not implemented yet
    }

    /** The fridges that held the unit: their excursions belong to its chain. */
    public Set<Ref> fridges() {
        return Set.of();   // red: not implemented yet
    }

    /** The reservation the unit is in now, or the one it left with. Null when there is none. */
    public Reservation current() {
        return null;   // red: not implemented yet
    }
}
