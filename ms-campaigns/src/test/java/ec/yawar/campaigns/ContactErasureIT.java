package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.CampaignService;
import ec.yawar.campaigns.application.ContactErasure;
import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/**
 * 90 days after a campaign ended nothing here says any more who was invited (YAW-411): the invitations lose the key of
 * their donor. The totals stay as they were.
 */
class ContactErasureIT extends ResultTests {

    private static final String APPOINTMENTS = "campaigns.appointments";
    private static final Duration KEPT = Duration.ofDays(90);
    private static final UUID OTHER_POINT = UUID.fromString("1b2c3d4e-5f60-4718-8a9b-0c1d2e3f4a5b");

    @Autowired CampaignService campaigns;
    @Autowired ContactErasure erasure;

    @Test
    void ninetyDaysAfterTheCloseTheInvitationsBelongToNobody_andTheTotalsStay() {
        List<UUID> donors = donors(6);
        Campaign campaign = invitedWithOneAppointment(donors);
        Instant closedAt = NOW.plus(Duration.ofDays(3));
        moveClockTo(closedAt);
        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));
        // Another campaign, launched while the first one waits, is not old yet when the first one is.
        moveClockTo(closedAt.plus(Duration.ofDays(60)));
        List<UUID> others = donors(2);
        Campaign younger = active(BloodType.A_POS, OTHER_POINT);
        deliver(COMMANDS, page(younger, others));
        others.forEach(donor -> ended(younger, donor, "SENT"));
        campaigns.close(younger.id(), OptionalLong.of(younger.version()));
        Totals before = results.totals(campaign.id());
        assertThat(before).isEqualTo(new Totals(6, 0, 5, 1, 1, 0));

        moveClockTo(closedAt.plus(KEPT));
        ContactErasure.Result erased = erasure.run();

        assertThat(erased).isEqualTo(new ContactErasure.Result(1, 6));
        assertThat(all("invitations")).filteredOn(invitation -> campaign.id().toString()
                .equals(invitation.getString("campaignId"))).hasSize(6)
                .allSatisfy(invitation -> assertThat(invitation.containsKey("donorKey")).isFalse());
        for (String collection : mongo.getCollectionNames()) {
            for (Document document : all(collection)) {
                donors.forEach(donor -> assertThat(document.toJson()).as(collection).doesNotContain(key(donor)));
            }
        }
        assertThat(results.totals(campaign.id())).isEqualTo(before);
        assertThat(all("invitations")).filteredOn(invitation -> younger.id().toString()
                .equals(invitation.getString("campaignId"))).hasSize(2)
                .allSatisfy(invitation -> assertThat(invitation.getString("donorKey")).isNotBlank());
        assertThat(erasure.run()).as("nothing is left to erase").isEqualTo(new ContactErasure.Result(0, 0));
    }

    @Test
    void untilTheLastMomentOfThose90DaysTheKeysStay() {
        List<UUID> donors = donors(3);
        Campaign campaign = invitedWithOneAppointment(donors);
        Instant closedAt = NOW.plus(Duration.ofDays(1));
        moveClockTo(closedAt);
        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));

        moveClockTo(closedAt.plus(KEPT).minusMillis(1));
        assertThat(erasure.run()).isEqualTo(new ContactErasure.Result(0, 0));
        assertThat(all("invitations")).allSatisfy(invitation ->
                assertThat(invitation.getString("donorKey")).isNotBlank());

        moveClockTo(closedAt.plus(KEPT));
        assertThat(erasure.run()).isEqualTo(new ContactErasure.Result(1, 3));
    }

    @Test
    void aCancelledCampaignIsForgottenTheSameWay() {
        List<UUID> donors = donors(4);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        ended(campaign, donors.get(0), "SENT");
        Instant cancelledAt = NOW.plus(Duration.ofHours(5));
        moveClockTo(cancelledAt);
        campaigns.cancel(campaign.id(), OptionalLong.of(campaign.version()));
        Totals before = results.totals(campaign.id());

        moveClockTo(cancelledAt.plus(KEPT));
        ContactErasure.Result erased = erasure.run();

        assertThat(erased).isEqualTo(new ContactErasure.Result(1, 4));
        assertThat(all("invitations")).hasSize(4)
                .allSatisfy(invitation -> assertThat(invitation.containsKey("donorKey")).isFalse());
        assertThat(results.totals(campaign.id())).isEqualTo(before);
    }

    /** The appointment is followed by its own key, so its donation still counts when nobody knows whose it was. */
    @Test
    void aDonationThatComesAfterTheErasureStillCounts() {
        List<UUID> donors = donors(5);
        UUID appointment = UUID.randomUUID();
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));
        deliver(APPOINTMENTS, booked(appointment, donors.get(0)));
        Instant closedAt = NOW.plus(Duration.ofDays(1));
        moveClockTo(closedAt);
        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));
        moveClockTo(closedAt.plus(KEPT));
        assertThat(erasure.run()).isEqualTo(new ContactErasure.Result(1, 5));

        ObjectNode donation = JSON.createObjectNode().put("donationId", UUID.randomUUID().toString())
                .put("appointmentId", appointment.toString()).put("donorId", donors.get(0).toString())
                .put("pointId", POINT.toString()).put("donatedAt", "2090-06-03T15:00:00Z").put("date", "2090-06-03");
        deliver(APPOINTMENTS, new Envelope(UUID.randomUUID(), "appointments.donation.recorded",
                appointment.toString(), 1, closedAt.plus(KEPT).plusSeconds(60), 1, "corr-" + UUID.randomUUID(), null, null,
                "ms-appointments", donation));

        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(5, 0, 5, 0, 1, 1));
    }

    /** 6 recipients: 5 invitations went out, 1 failed, and one of the invited booked. */
    private Campaign invitedWithOneAppointment(List<UUID> donors) {
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.subList(1, donors.size()).forEach(donor -> ended(campaign, donor, "SENT"));
        ended(campaign, donors.get(0), "FAILED");
        deliver(APPOINTMENTS, booked(UUID.randomUUID(), donors.get(1)));
        return campaign;
    }

    private Envelope booked(UUID appointment, UUID donor) {
        ObjectNode payload = JSON.createObjectNode().put("appointmentId", appointment.toString())
                .put("donorId", donor.toString()).put("slotId", UUID.randomUUID().toString())
                .put("pointId", POINT.toString()).put("date", "2090-03-10");
        return new Envelope(UUID.randomUUID(), "appointments.appointment.booked", appointment.toString(), 0,
                clock.instant().plusSeconds(60), 1, "corr-" + UUID.randomUUID(), null, null, "ms-appointments",
                payload);
    }
}
