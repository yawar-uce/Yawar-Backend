package ec.yawar.inventory.domain;

/** Why a unit that was AVAILABLE or RESERVED went back to QUARANTINE. */
public enum QuarantineReason implements StatusChangeReason {
    /** An excursion of the fridge that keeps the unit exceeded the allowed time (HU-15). */
    COLD_CHAIN_EXCURSION,
    /** A staff member blocked the unit. */
    MANUAL
}
