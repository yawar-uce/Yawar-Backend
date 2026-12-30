package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.donors.application.port.AudienceCandidates;
import ec.yawar.donors.application.port.AudienceCandidates.Page;
import ec.yawar.donors.domain.BloodType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Who may be invited by a campaign (YAW-407), one condition per test. Every test has a donor who fulfils everything
 * next to the one who fails a single condition, so an answer that is simply empty never passes.
 */
class AudienceCandidatesIT extends AbstractAudienceIT {

    private static final BloodType TYPE = BloodType.O_NEGATIVE;

    @Autowired AudienceCandidates candidates;

    private final UUID point = UUID.randomUUID();

    @Test
    void theDonorsOfTheTypeComeBackInIdOrder() {
        List<UUID> donors = invitable(point, TYPE, 3);

        Page page = candidates.next(TYPE, point, null, 500);

        assertThat(page.donors()).containsExactlyElementsOf(sorted(donors));
        assertThat(page.more()).isFalse();
        assertThat(page.unreadable()).isZero();
        assertThat(page.last()).isEqualTo(sorted(donors).getLast());
    }

    @Test
    void aDonorOfAnotherTypeIsLeftOut() {
        UUID expected = invitable(point, TYPE);
        invitable(point, BloodType.O_POSITIVE);
        invitable(point, BloodType.AB_NEGATIVE);

        assertThat(candidates.next(TYPE, point, null, 500).donors()).containsExactly(expected);
    }

    @Test
    void aDonorWhoCannotDonateYetIsLeftOut() {
        UUID expected = invitable(point, TYPE);
        UUID deferred = invitable(point, TYPE);
        jdbc.sql("UPDATE donor SET eligible = false, next_eligible_date = current_date + 30 WHERE id = ?")
                .param(deferred).update();

        assertThat(candidates.next(TYPE, point, null, 500).donors()).containsExactly(expected);
    }

    @Test
    void aDonorWhoNeverAllowedCommunicationsIsLeftOut() {
        UUID expected = invitable(point, TYPE);
        UUID silent = donorRow(point, TYPE);
        consent(silent, "DATA_PROCESSING");

        assertThat(candidates.next(TYPE, point, null, 500).donors()).containsExactly(expected);
    }

    @Test
    void aDonorWhoWithdrewCommunicationsIsLeftOutAndComesBackWhenTheyAllowThemAgain() {
        UUID expected = invitable(point, TYPE);
        UUID changed = invitable(point, TYPE);
        revoke(changed, "COMMUNICATIONS");

        assertThat(candidates.next(TYPE, point, null, 500).donors()).containsExactly(expected);

        consent(changed, "COMMUNICATIONS");

        assertThat(candidates.next(TYPE, point, null, 500).donors()).containsExactlyInAnyOrder(expected, changed);
    }

    @Test
    void anAnonymizedDonorIsLeftOut() {
        UUID expected = invitable(point, TYPE);
        UUID gone = invitable(point, TYPE);
        // What the deletion of the account leaves, except that the consent is still there: the row alone must be enough.
        jdbc.sql("UPDATE donor SET anonymized_at = now(), blood_type = NULL, blood_type_key_id = NULL, "
                + "preferred_point_id = NULL WHERE id = ?").param(gone).update();
        jdbc.sql("UPDATE donor SET preferred_point_id = NULL WHERE id = ?").param(expected).update();

        // Without a point: the anonymized donor has none any more.
        List<UUID> all = readAll(null);

        assertThat(all).contains(expected).doesNotContain(gone);
    }

    @Test
    void withAPointOnlyItsDonorsAndWithoutAPointTheDonorsOfEveryPoint() {
        UUID here = invitable(point, TYPE);
        UUID otherPoint = UUID.randomUUID();
        UUID there = invitable(otherPoint, TYPE);
        UUID nowhere = invitable(null, TYPE);
        UUID otherType = invitable(point, BloodType.B_POSITIVE);

        assertThat(candidates.next(TYPE, point, null, 500).donors()).containsExactly(here);
        assertThat(candidates.next(TYPE, otherPoint, null, 500).donors()).containsExactly(there);
        // Other test classes leave donors in this database: only what is known is asserted.
        assertThat(readAll(null)).contains(here, there, nowhere).doesNotContain(otherType);
    }

    @Test
    void thePagesCountRowsReadAndNoDonorComesTwice() {
        List<UUID> wanted = invitable(point, TYPE, 4);
        invitable(point, BloodType.A_POSITIVE, 3);

        List<UUID> found = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        UUID after = null;
        Page page;
        do {
            page = candidates.next(TYPE, point, after, 3);
            found.addAll(page.donors());
            sizes.add(page.donors().size());
            assertThat(page.donors()).hasSizeLessThanOrEqualTo(3);
            after = page.last();
        } while (page.more());

        // Seven rows, three per page: three pages, and the last one says that nothing follows.
        assertThat(sizes).hasSize(3);
        assertThat(found).containsExactlyElementsOf(sorted(wanted));
        assertThat(candidates.next(TYPE, point, after, 3)).isEqualTo(new Page(List.of(), null, false, 0));
    }

    @Test
    void aRowThatCannotBeDecryptedIsLeftOutAndCounted() {
        UUID expected = invitable(point, TYPE);
        UUID altered = invitable(point, TYPE);
        UUID otherKey = invitable(point, TYPE);
        UUID tooShort = invitable(point, TYPE);
        jdbc.sql("UPDATE donor SET blood_type = set_byte(blood_type, 20, get_byte(blood_type, 20) # 1) WHERE id = ?")
                .param(altered).update();
        jdbc.sql("UPDATE donor SET blood_type_key_id = 'a-key-that-is-gone' WHERE id = ?").param(otherKey).update();
        jdbc.sql("UPDATE donor SET blood_type = '\\x0102'::bytea WHERE id = ?").param(tooShort).update();

        try {
            Page page = candidates.next(TYPE, point, null, 500);

            assertThat(page.donors()).containsExactly(expected);
            assertThat(page.unreadable()).isEqualTo(3);
        } finally {
            remove(altered, otherKey, tooShort);
        }
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private List<UUID> readAll(UUID pointId) {
        List<UUID> found = new ArrayList<>();
        UUID after = null;
        Page page;
        do {
            page = candidates.next(TYPE, pointId, after, 500);
            found.addAll(page.donors());
            after = page.last();
        } while (page.more());
        return found;
    }

    /** As PostgreSQL orders uuid values: by their bytes, unsigned. */
    private static List<UUID> sorted(List<UUID> ids) {
        return ids.stream().sorted(Comparator.comparing(UUID::toString)).toList();
    }
}
