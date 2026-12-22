package ec.yawar.inventory.domain;

/**
 * Why a unit was discarded (RF-20, HU-20: a discard always has a reason). {@link #EXPIRED} is set by the expiry job
 * and {@link #COLD_CHAIN_BREACH} by an excursion or by staff; the others only by staff.
 */
public enum DiscardReason implements StatusChangeReason {
    EXPIRED,
    COLD_CHAIN_BREACH,
    DAMAGED,
    CONTAMINATED,
    FAILED_SCREENING,
    OTHER;

    /** Reasons a person may choose; {@link #EXPIRED} belongs to the expiry job alone. */
    public boolean manual() {
        return this != EXPIRED;
    }
}
