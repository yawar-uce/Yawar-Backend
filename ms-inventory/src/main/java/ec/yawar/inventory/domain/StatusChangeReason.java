package ec.yawar.inventory.domain;

/** Why a unit changed state, for the changes that have a reason: a discard and a quarantine. */
public sealed interface StatusChangeReason permits DiscardReason, QuarantineReason {

    /** The name stored in the history of the unit and shown by the API. */
    String name();
}
