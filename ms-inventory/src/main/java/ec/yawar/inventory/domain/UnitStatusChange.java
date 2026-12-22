package ec.yawar.inventory.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * One change of state of a blood unit, as the aggregate saw it happen. Who made it and when are added by the store,
 * which writes the change in the transaction that saves the unit.
 *
 * @param from        the status the unit left; null for the creation of the unit
 * @param to          the status the unit took
 * @param reason      a {@link DiscardReason} when {@code to} is DISCARDED (always), a {@link QuarantineReason} when a
 *                    unit goes back to QUARANTINE; null for every other change, the creation included
 * @param note        the note of the discard or of the quarantine as stored; null when there is none
 * @param excursionId the cold-chain excursion that caused the change; null when it was not an excursion
 */
public record UnitStatusChange(UnitStatus from, UnitStatus to, StatusChangeReason reason, String note,
        UUID excursionId) {

    public UnitStatusChange {
        Objects.requireNonNull(to, "to");
        boolean fits = switch (to) {
            case DISCARDED -> reason instanceof DiscardReason;
            case QUARANTINE -> from == null ? reason == null : reason instanceof QuarantineReason;
            default -> reason == null;
        };
        if (!fits) {
            throw new IllegalArgumentException("the reason does not fit a change to " + to);
        }
        if (reason == null && (note != null || excursionId != null)) {
            throw new IllegalArgumentException("only a change with a reason has a note or an excursion");
        }
    }

    /** A change that no excursion caused. */
    public UnitStatusChange(UnitStatus from, UnitStatus to, StatusChangeReason reason, String note) {
        this(from, to, reason, note, null);
    }
}
