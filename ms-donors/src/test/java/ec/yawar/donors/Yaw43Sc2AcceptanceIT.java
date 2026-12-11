package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.platform.envelope.Envelope;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/**
 * YAW-43 scenario 2: the effect of a donation happens once however it arrives (the same event more than once, in
 * parallel, or two donations in the opposite order), and a donation that changes nothing, or belongs to a donor that
 * was anonymized, publishes nothing.
 */
class Yaw43Sc2AcceptanceIT extends AbstractDonationIT {

    @Test
    void yaw43_sc2_theSameEventDeliveredThreeTimesHasOneEffectAndOneOutboxRow() throws Exception {
        Registered donor = donor("MALE");
        Envelope event = donation(donor.id(), eligibility.today());

        deliver(event);
        deliver(event);
        deliver(event);

        assertThat(inboxRows(event.eventId())).isEqualTo(1);
        assertThat(version(donor.id())).isEqualTo(2);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);
        assertThat(count("outbox", "aggregate_id = ? AND event_type = 'donors.eligibility.changed' "
                + "AND aggregate_version = 2", donor.id().toString())).isEqualTo(1);
    }

    @Test
    void yaw43_sc2_theSameEventDeliveredAtTheSameTimeHasOneEffectToo() throws Exception {
        Registered donor = donor("FEMALE");
        Envelope event = donation(donor.id(), eligibility.today());
        Callable<Boolean> delivery = () -> {
            deliver(event);
            return true;
        };

        atOnce(List.of(delivery, delivery, delivery, delivery));

        assertThat(inboxRows(event.eventId())).isEqualTo(1);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);
        assertThat(version(donor.id())).isEqualTo(2);
    }

    @Test
    void yaw43_sc2_twoDonationsInTheOppositeOrderLeaveTheLaterDateAndTheOlderPublishesNothing() throws Exception {
        LocalDate today = eligibility.today();
        LocalDate earlier = today.minusDays(40);
        LocalDate later = today.minusDays(5);

        Registered newestFirst = donor("MALE");
        deliver(donation(newestFirst.id(), later));
        assertThat(snapshotVersions(newestFirst.id())).containsExactly(0L, 1L, 2L);
        deliver(donation(newestFirst.id(), earlier));

        Registered oldestFirst = donor("MALE");
        deliver(donation(oldestFirst.id(), earlier));
        // Forty days ago, a man must still wait: that deferral is published, and the later one replaces it.
        assertThat(snapshotVersions(oldestFirst.id())).containsExactly(0L, 1L, 2L);
        deliver(donation(oldestFirst.id(), later));

        for (Registered donor : new Registered[] {newestFirst, oldestFirst}) {
            assertThat(lastDonation(donor.id())).isEqualTo(later);
            assertThat(stored(donor.id())).containsEntry("eligible", false)
                    .containsEntry("next_eligible_date", java.sql.Date.valueOf(later.plusMonths(3)));
        }
        // The older one arriving second changed nothing: no version, no event.
        assertThat(version(newestFirst.id())).isEqualTo(2);
        assertThat(snapshotVersions(newestFirst.id())).containsExactly(0L, 1L, 2L);
        // The later one arriving second moved the deferral: one more version, one more event, the date of the later one.
        assertThat(snapshotVersions(oldestFirst.id())).containsExactly(0L, 1L, 2L, 3L);
        assertThat(payloadOf(snapshots(oldestFirst.id()).getLast(), "$.nextEligibleDate"))
                .isEqualTo(later.plusMonths(3).toString());
    }

    @Test
    void yaw43_sc2_aDonationThatLeavesTheEligibilityAsItWasPublishesNothing() throws Exception {
        Registered donor = donor("MALE");
        Envelope first = donation(donor.id(), eligibility.today());
        deliver(first);
        // A second donation on the same day: the date is the same and so is the deferral.
        Envelope sameDay = donation(donor.id(), eligibility.today());

        deliver(sameDay);

        assertThat(inboxRows(sameDay.eventId())).isEqualTo(1);
        assertThat(version(donor.id())).isEqualTo(2);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);
    }

    @Test
    void yaw43_sc2_theDonationOfAnAnonymizedDonorIsKeptAndAnnouncesNothing() throws Exception {
        Registered donor = donor("FEMALE");
        jdbc.sql("UPDATE donor SET user_id = ?, birth_date = NULL, sex = NULL, profile_complete = false, "
                + "eligible = false, anonymized_at = now(), version = version + 1 WHERE id = ?")
                .params(UUID.randomUUID(), donor.id()).update();
        long version = version(donor.id());
        List<Long> snapshots = snapshotVersions(donor.id());
        LocalDate date = eligibility.today().minusDays(2);

        deliver(donation(donor.id(), date));

        assertThat(lastDonation(donor.id())).isEqualTo(date);
        assertThat(version(donor.id())).isEqualTo(version);
        assertThat(snapshotVersions(donor.id())).isEqualTo(snapshots);
        assertThat(stored(donor.id())).containsEntry("eligible", false).containsEntry("next_eligible_date", null);
    }

    @Test
    void yaw43_sc2_olderDonationsNeverMoveTheLastDateBackAndTheLatestKeepsItsOwnDonationId() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();
        Envelope latest = donation(UUID.randomUUID(), donor.id(), today.minusDays(1));
        deliver(latest);
        for (int i = 0; i < 3; i++) {
            deliver(donation(donor.id(), today.minusDays(30 + i)));
        }

        assertThat(lastDonation(donor.id())).isEqualTo(today.minusDays(1));
        assertThat(jdbc.sql("SELECT donation_id FROM last_donation WHERE donor_id = ?").param(donor.id())
                .query(UUID.class).single().toString()).isEqualTo(latest.payload().get("donationId").asString());
    }
}
