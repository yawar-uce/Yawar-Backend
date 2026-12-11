package ec.yawar.coldchain.domain;

/**
 * What the processor does with a reading of a sensor that is not a registered fridge (ADR-049: there is no foreign
 * key, so this is its decision). Both policies count the reading; they differ in whether it is kept.
 */
public enum UnknownFridgePolicy {
    /** Keep it: the fridge may be registered a moment later and its history starts with the first reading. */
    STORE,
    /** Throw it away: only registered fridges have a history. */
    DROP;

    public boolean keeps() {
        return this == STORE;
    }
}
