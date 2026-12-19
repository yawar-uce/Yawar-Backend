package ec.yawar.inventory.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of a blood unit (State pattern, YAW-DOC-07 §7.3.3). The table of allowed transitions lives here and only
 * here; {@link BloodUnit} asks it before every change, so an invalid transition is a domain error wherever it starts.
 *
 * <pre>
 * QUARANTINE ──▶ AVAILABLE ──▶ RESERVED ──▶ IN_TRANSIT ──▶ DELIVERED
 *     ▲              │  ▲          │             │
 *     └──────────────┘  └──────────┘             │
 *     └───────── from RESERVED too               │
 * any state except DELIVERED and DISCARDED ──▶ DISCARDED
 * </pre>
 * RN-06: a quarantined or discarded unit can be neither reserved nor dispatched.
 */
public enum UnitStatus {
    QUARANTINE,
    AVAILABLE,
    RESERVED,
    IN_TRANSIT,
    DELIVERED,
    DISCARDED;

    public Set<UnitStatus> next() {
        return switch (this) {
            case QUARANTINE -> EnumSet.of(AVAILABLE, DISCARDED);
            case AVAILABLE -> EnumSet.of(RESERVED, QUARANTINE, DISCARDED);
            case RESERVED -> EnumSet.of(AVAILABLE, IN_TRANSIT, QUARANTINE, DISCARDED);
            case IN_TRANSIT -> EnumSet.of(DELIVERED, DISCARDED);
            case DELIVERED, DISCARDED -> EnumSet.noneOf(UnitStatus.class);
        };
    }

    public boolean canBecome(UnitStatus target) {
        return next().contains(target);
    }

    /** Nothing changes any more: delivered to a hospital or discarded. */
    public boolean isFinal() {
        return next().isEmpty();
    }
}
