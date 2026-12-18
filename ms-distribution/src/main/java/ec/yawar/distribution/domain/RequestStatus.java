package ec.yawar.distribution.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of a request. The table of allowed transitions lives here and only here; {@link DistributionRequest} asks it
 * before every change.
 *
 * <pre>
 * PENDING ──▶ RESERVED ──▶ DISPATCHED ──▶ DELIVERED
 *    ▲ └─ new attempt       │
 *    └──── units lost ──────┘ (from RESERVED and DISPATCHED)
 * PENDING, RESERVED ──▶ REJECTED, CANCELLED, FAILED       DISPATCHED ──▶ FAILED
 * CANCELLED, REJECTED ──▶ DISPATCHED (the units had already left), FAILED (the release was refused)
 * </pre>
 */
public enum RequestStatus {
    PENDING,
    RESERVED,
    DISPATCHED,
    DELIVERED,
    REJECTED,
    CANCELLED,
    FAILED;

    public Set<RequestStatus> next() {
        return switch (this) {
            case PENDING -> EnumSet.of(PENDING, RESERVED, REJECTED, CANCELLED, FAILED);
            case RESERVED -> EnumSet.of(PENDING, DISPATCHED, REJECTED, CANCELLED, FAILED);
            case DISPATCHED -> EnumSet.of(PENDING, DELIVERED, FAILED);
            case REJECTED, CANCELLED -> EnumSet.of(DISPATCHED, FAILED);
            case DELIVERED, FAILED -> EnumSet.noneOf(RequestStatus.class);
        };
    }

    public boolean canBecome(RequestStatus target) {
        return next().contains(target);
    }
}
