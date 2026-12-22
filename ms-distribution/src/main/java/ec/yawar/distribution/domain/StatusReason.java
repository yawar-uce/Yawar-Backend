package ec.yawar.distribution.domain;

/** Why a request is in its status. Part of the API contract; null for the normal steps. */
public enum StatusReason {
    INSUFFICIENT_STOCK,
    /** ms-inventory did not answer in time. */
    SAGA_TIMEOUT,
    CANCELLED_BY_HOSPITAL,
    UNIT_BLOCKED,
    UNIT_DISCARDED,
    /** The reservation was not dispatched within its time to live. */
    RESERVATION_EXPIRED,
    /** Several reservations in a row expired: nobody attends the request. */
    RESERVATION_ABANDONED,
    UNIT_NOT_ELIGIBLE,
    RESERVATION_NOT_FOUND,
    INVALID_RESERVATION_STATE,
    RELEASED_BEFORE_RESERVED,
    /** The request had been closed, but its units were already on their way. */
    UNITS_ALREADY_LEFT
}
