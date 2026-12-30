package ec.yawar.notifications.application.invitation;

/** How an invitation ended, as the contract of ms-campaigns names it. Only SENT counts there as invited. */
public enum InvitationOutcome {
    /** Telegram or the mail server took it. */
    SENT,
    /** Every try failed, or there is no address. */
    FAILED,
    /** No consent COMMUNICATIONS in force, or nobody knows the donor. */
    SKIPPED_CONSENT,
    /** The donor asked for no more invitations. */
    SKIPPED_OPT_OUT
}
