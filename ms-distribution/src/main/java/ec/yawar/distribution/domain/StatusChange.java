package ec.yawar.distribution.domain;

import java.time.Instant;

/**
 * One entry of the history of a request.
 *
 * @param from   null when the request was created
 * @param reason null for the normal steps
 * @param actor  the user id of who asked for the change, or {@link #SYSTEM}
 */
public record StatusChange(RequestStatus from, RequestStatus to, StatusReason reason, String actor, Instant at) {

    /** The actor of what nobody asked for: an answer of ms-inventory or a job. */
    public static final String SYSTEM = "system";
}
