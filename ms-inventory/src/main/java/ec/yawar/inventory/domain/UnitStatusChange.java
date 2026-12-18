package ec.yawar.inventory.domain;

import java.util.Objects;

/**
 * One change of state of a blood unit, as the aggregate saw it happen. Who made it and when are added by the store,
 * which writes the change in the transaction that saves the unit.
 *
 * @param from   the status the unit left; null for the creation of the unit
 * @param to     the status the unit took
 * @param reason why the unit was discarded; null unless {@code to} is DISCARDED
 * @param note   the note of the discard as stored; null when there is none
 */
public record UnitStatusChange(UnitStatus from, UnitStatus to, DiscardReason reason, String note) {

    public UnitStatusChange {
        Objects.requireNonNull(to, "to");
        if (reason != null && to != UnitStatus.DISCARDED) {
            throw new IllegalArgumentException("only a discard has a reason");
        }
    }
}
