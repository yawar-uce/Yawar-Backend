package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.donors.infrastructure.scheduling.EligibilityPublicationJob;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * YAW-43 scenario 1: a donation recorded by ms-appointments updates the last donation date and, when the minimum
 * interval (RN-01) makes the donor wait, publishes the new eligibility with the next version of the donor. The interval
 * is three months for men and four for women (the defaults), and the longer one when the sex is not known.
 */
class Yaw43Sc1AcceptanceIT extends AbstractDonationIT {

    @Autowired EligibilityPublicationJob job;

    @Test
    void yaw43_sc1_aRecordedDonationSetsTheLastDateAndPublishesTheDeferralWithTheNextVersion() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();
        var event = donation(donor.id(), today);

        deliver(event);

        assertThat(lastDonation(donor.id())).isEqualTo(today);
        assertThat(jdbc.sql("SELECT donation_id FROM last_donation WHERE donor_id = ?").param(donor.id())
                .query(UUID.class).single().toString())
                .isEqualTo(event.payload().get("donationId").asString());
        // Registration (0), the completed profile (1) and the donation (2).
        assertThat(version(donor.id())).isEqualTo(2);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);
        var snapshot = snapshots(donor.id()).getLast();
        assertThat(payloadOf(snapshot, "$.eligible")).isEqualTo("false");
        assertThat(payloadOf(snapshot, "$.nextEligibleDate")).isEqualTo(today.plusMonths(3).toString());
        assertThat(payloadOf(snapshot, "$.profileComplete")).isEqualTo("true");
        assertThat(payloadOf(snapshot, "$.userId")).isEqualTo(donor.sub().toString());
        assertThat(payloadOf(snapshot, "$.donorId")).isEqualTo(donor.id().toString());
        assertThat(inboxRows(event.eventId())).isEqualTo(1);
    }

    @Test
    void yaw43_sc1_menWaitThreeMonthsWomenFourAndAnUnknownSexTheLonger() throws Exception {
        LocalDate today = eligibility.today();
        Registered man = donor("MALE");
        Registered woman = donor("FEMALE");
        Registered unknown = donor(null);

        deliver(donation(man.id(), today));
        deliver(donation(woman.id(), today));
        deliver(donation(unknown.id(), today));

        assertThat(stored(man.id()).get("next_eligible_date")).isEqualTo(java.sql.Date.valueOf(today.plusMonths(3)));
        assertThat(stored(woman.id()).get("next_eligible_date")).isEqualTo(java.sql.Date.valueOf(today.plusMonths(4)));
        assertThat(stored(unknown.id()).get("next_eligible_date")).isEqualTo(java.sql.Date.valueOf(today.plusMonths(4)));
        for (Registered donor : new Registered[] {man, woman, unknown}) {
            assertThat(stored(donor.id()).get("eligible")).isEqualTo(false);
            assertThat(payloadOf(snapshots(donor.id()).getLast(), "$.nextEligibleDate"))
                    .isEqualTo(((java.sql.Date) stored(donor.id()).get("next_eligible_date")).toString());
        }
    }

    @Test
    void yaw43_sc1_aDonationOlderThanTheIntervalPublishesNothing() throws Exception {
        Registered donor = donor("FEMALE");
        LocalDate longAgo = eligibility.today().minusMonths(5);

        deliver(donation(donor.id(), longAgo));

        // The date is kept for the next donation, and the donor stays eligible: no change, no version, no event.
        assertThat(lastDonation(donor.id())).isEqualTo(longAgo);
        assertThat(version(donor.id())).isEqualTo(1);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L);
        assertThat(stored(donor.id()).get("eligible")).isEqualTo(true);
    }

    @Test
    void yaw43_sc1_theDeferralEndsWhenTheHourlyJobPublishesTheRelease() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();
        deliver(donation(donor.id(), today.minusMonths(3).plusDays(1)));
        LocalDate until = ((java.sql.Date) stored(donor.id()).get("next_eligible_date")).toLocalDate();
        assertThat(until).isAfter(today);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);

        // The day the interval ends nothing changes by itself: the job releases the donor with a snapshot of its own.
        job.run(until);

        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L, 3L);
        var release = snapshots(donor.id()).getLast();
        assertThat(payloadOf(release, "$.eligible")).isEqualTo("true");
        assertThat(payloadOf(release, "$.nextEligibleDate")).isNull();
        assertThat(stored(donor.id())).containsEntry("eligible", true).containsEntry("next_eligible_date", null);
    }
}
