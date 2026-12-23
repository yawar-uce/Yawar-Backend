package ec.yawar.appointments.domain;

/** Lifecycle of a donation point. CLOSED is final: a closed point is never offered again. */
public enum PointStatus {
    ACTIVE, CLOSED
}
