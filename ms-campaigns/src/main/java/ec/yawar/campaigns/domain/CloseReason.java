package ec.yawar.campaigns.domain;

/** Why a campaign is CLOSED. */
public enum CloseReason {
    /** Staff closed it. */
    MANUAL,
    /** Its last day passed. */
    EXPIRED,
    /** At the launch nobody could be invited. */
    NO_RECIPIENTS
}
