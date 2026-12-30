package ec.yawar.campaigns.domain;

/** {@code DRAFT → READY → ACTIVE → CLOSED}, and {@code CANCELLED} from any of the first three. */
public enum CampaignStatus {
    DRAFT, READY, ACTIVE, CLOSED, CANCELLED;

    /** Open campaigns are the ones that count for "one per blood type and point". */
    public boolean open() {
        return this == DRAFT || this == READY || this == ACTIVE;
    }
}
