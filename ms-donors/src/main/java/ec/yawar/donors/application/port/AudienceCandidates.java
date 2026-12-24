package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.BloodType;
import java.util.List;
import java.util.UUID;

/**
 * The donors a campaign may invite (YAW-407): the requested blood type, able to donate now, with the consent
 * COMMUNICATIONS in force, not anonymized and, when a point is given, with that preferred point.
 *
 * <p>Read in pages by donor id, so an audience of any size never sits in memory at once. Everything but the blood type
 * is decided by the database; the type is health data encrypted with a random IV, so the database cannot compare it:
 * each page is decrypted in memory and only the ids of the type come back. The type is never part of a query.
 */
public interface AudienceCandidates {

    /** Rows read per page by the callers of this port. */
    int PAGE_SIZE = 500;

    /**
     * @param pointId preferred donation point, or {@code null} for every point
     * @param after   the {@link Page#last()} of the page before, or {@code null} for the first page
     * @param limit   rows to read at most (not donors to return: rows of another type are read and left out)
     */
    Page next(BloodType type, UUID pointId, UUID after, int limit);

    /**
     * @param donors     ids of the donors of the type among the rows read, in id order
     * @param last       id of the last row read, of the type or not; {@code null} when no row was read
     * @param more       whether a next page may hold rows (this one was full)
     * @param unreadable rows whose blood type could not be decrypted (another key, altered data): left out
     */
    record Page(List<UUID> donors, UUID last, boolean more, int unreadable) {
    }
}
