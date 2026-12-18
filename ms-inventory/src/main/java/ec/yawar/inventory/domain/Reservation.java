package ec.yawar.inventory.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The answer of ms-inventory to one {@code ReserveUnits} command of the dispatch saga. Its id is chosen by
 * ms-distribution, which makes every command about it idempotent: the row is the memory of what was decided.
 *
 * <p>All or nothing: a reservation is CONFIRMED with exactly {@code quantity} units or REJECTED with none.
 * CONFIRMED → RELEASED (compensation, or the time to live ran out) or DISPATCHED → DELIVERED.
 *
 * @param requestId  the hospital request of ms-distribution (an id of another service); null in a tombstone
 * @param bankId     the site asked for, or null when any site would do
 * @param expiresAt  until when a CONFIRMED reservation holds its units; null otherwise
 * @param version    optimistic-lock version as stored, the {@code aggregateVersion} of the reservation events
 */
public record Reservation(UUID id, UUID requestId, UUID bankId, BloodType bloodType, Component component,
        int quantity, Status status, RejectionReason rejectionReason, Instant expiresAt, long version) {

    public enum Status { CONFIRMED, REJECTED, RELEASED, DISPATCHED, DELIVERED }

    /** Why a reservation was not made, or why it ended. Part of the event contract. */
    public enum RejectionReason {
        /** Fewer available, unexpired units than asked for (units held by a reservation in flight count as taken). */
        INSUFFICIENT_STOCK,
        /** A release for this id arrived before its reserve: the saga had already given up. */
        RELEASED_BEFORE_RESERVED
    }

    /** Why a CONFIRMED reservation was released. Part of the event contract. */
    public enum ReleaseReason {
        /** ms-distribution asked for it (compensation of the saga). */
        REQUESTED,
        /** The reservation was not dispatched within its time to live. */
        EXPIRED,
        /** One of its units was quarantined or discarded: the reservation no longer holds its whole quantity. */
        UNIT_BLOCKED
    }

    public Reservation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(status, "status");
        if (quantity < 0) {
            throw new IllegalArgumentException("quantity must be >= 0");
        }
    }

    public static Reservation confirmed(UUID id, UUID requestId, UUID bankId, BloodType bloodType,
            Component component, int quantity, Instant expiresAt) {
        Objects.requireNonNull(expiresAt, "expiresAt");
        return new Reservation(id, requestId, bankId, bloodType, component, quantity, Status.CONFIRMED, null,
                expiresAt, 0);
    }

    public static Reservation rejected(UUID id, UUID requestId, UUID bankId, BloodType bloodType,
            Component component, int quantity, RejectionReason reason) {
        Objects.requireNonNull(reason, "reason");
        return new Reservation(id, requestId, bankId, bloodType, component, quantity, Status.REJECTED, reason, null,
                0);
    }

    /** A release that arrived for an id never seen: remembered, so that a late reserve for it is refused. */
    public static Reservation tombstone(UUID id) {
        return new Reservation(id, null, null, null, null, 0, Status.RELEASED,
                RejectionReason.RELEASED_BEFORE_RESERVED, null, 0);
    }

    public boolean isTombstone() {
        return status == Status.RELEASED && rejectionReason == RejectionReason.RELEASED_BEFORE_RESERVED;
    }

    public boolean isExpired(Instant now) {
        return status == Status.CONFIRMED && expiresAt != null && !expiresAt.isAfter(now);
    }

    /** CONFIRMED → RELEASED. */
    public Reservation release() {
        return to(Status.RELEASED, Status.CONFIRMED);
    }

    /** CONFIRMED → DISPATCHED. */
    public Reservation dispatch() {
        return to(Status.DISPATCHED, Status.CONFIRMED);
    }

    /** DISPATCHED → DELIVERED. */
    public Reservation deliver() {
        return to(Status.DELIVERED, Status.DISPATCHED);
    }

    private Reservation to(Status target, Status required) {
        if (status != required) {
            throw new InvalidReservationStateException(status, target);
        }
        return new Reservation(id, requestId, bankId, bloodType, component, quantity, target, rejectionReason, null,
                version);
    }

    public Reservation withVersion(long storedVersion) {
        return new Reservation(id, requestId, bankId, bloodType, component, quantity, status, rejectionReason,
                expiresAt, storedVersion);
    }

    /** The reservation is not in the state the command needs. Nothing changed. */
    public static class InvalidReservationStateException extends RuntimeException {

        public static final String ERROR_CODE = "invalid-reservation-state";

        private final Status from;
        private final Status to;

        public InvalidReservationStateException(Status from, Status to) {
            super("a reservation cannot go from " + from + " to " + to);
            this.from = from;
            this.to = to;
        }

        public Status from() {
            return from;
        }

        public Status to() {
            return to;
        }
    }
}
