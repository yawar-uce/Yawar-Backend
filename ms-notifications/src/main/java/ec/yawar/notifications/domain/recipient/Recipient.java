package ec.yawar.notifications.domain.recipient;

import java.util.UUID;

/**
 * What this service knows about a donor from the events of ms-donors. They arrive in any order and more than once, so
 * each group of values keeps the version of the donor it came from and only a higher one replaces it.
 *
 * @param userId         Keycloak {@code sub}: joins a token to the donor; null while it is not known
 * @param communications consent COMMUNICATIONS; false also while it is not known
 * @param eligible       can donate now; null while it is not known
 * @param erased         DATA_PROCESSING was revoked, that is, the account was deleted. It never comes back
 */
public record Recipient(UUID donorId, String userId, boolean communications, long consentVersion, Boolean eligible,
        long eligibilityVersion, boolean erased) {

    private static final long NEVER = -1;

    /** A donor nobody has told us about yet. */
    public static Recipient unknown(UUID donorId) {
        return new Recipient(donorId, null, false, NEVER, null, NEVER, false);
    }

    public Recipient withCommunications(boolean granted, long version) {
        return erased || version <= consentVersion ? this
                : new Recipient(donorId, userId, granted, version, eligible, eligibilityVersion, false);
    }

    public Recipient withEligibility(String user, boolean canDonate, long version) {
        return erased || version <= eligibilityVersion ? this
                : new Recipient(donorId, user, communications, consentVersion, canDonate, version, false);
    }

    /** The wait after a donation ended just now, and the donor agreed to be told. A first snapshot is not a change. */
    public boolean canDonateAgainSince(Recipient before) {
        return communications && Boolean.FALSE.equals(before.eligible) && Boolean.TRUE.equals(eligible);
    }

    /** Only the id is left, so that a late event finds that the donor is gone. */
    public Recipient erase() {
        return new Recipient(donorId, null, false, NEVER, null, NEVER, true);
    }
}
