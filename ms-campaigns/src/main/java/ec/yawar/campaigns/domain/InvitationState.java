package ec.yawar.campaigns.domain;

/** Where one invitation is. Only SENT counts as invited. */
public enum InvitationState {
    /** Handed to ms-notifications; its end is not known yet. */
    PENDING,
    SENT,
    FAILED,
    SKIPPED_CONSENT,
    SKIPPED_OPT_OUT,
    /** The campaign was cancelled before it went out. */
    CANCELLED
}
