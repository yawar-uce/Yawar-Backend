package ec.yawar.coldchain.domain;

/** The state of an excursion row: open until a reading back in range closes it (at most one open per fridge). */
public enum ExcursionStatus {
    OPEN, CLOSED
}
