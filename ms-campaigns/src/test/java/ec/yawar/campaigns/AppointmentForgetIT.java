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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a forgotten donor, or a campaign that ended long ago, leaves of the appointments (YAW-430): an anonymous tally
 * of what counts, and nothing of the rest. The totals stay as they were.
 */
class AppointmentForgetIT extends ResultTests {

    private static final String APPOINTMENTS = "campaigns.appointments";
    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";
    private static final String DONATION = "appointments.donation.recorded";
    private static final Instant LATER = NOW.plus(Duration.ofHours(1));

    @Autowired CampaignService campaigns;
    @Autowired ContactErasure erasure;

    @ParameterizedTest
    @ValueSource(strings = {"COMMUNICATIONS", "DATA_PROCESSING"})
    void aDonorWhoWithdrawsLeavesOnlyAnonymousTalliesOfWhatCounts(String purpose) {
        Scene scene = scene();
        Totals before = results.totals(scene.campaign.id());
        assertThat(before).isEqualTo(new Totals(2, 0, 2, 0, 2, 1));

        revoke(scene.forgotten, purpose);
        revoke(scene.forgotten, purpose);

        assertThat(results.totals(scene.campaign.id())).isEqualTo(before);
        assertOnlyTalliesAreLeftOf(scene);
        // Whatever comes later of those appointments finds nothing.
        scene.appointmentsOfTheForgotten.forEach(appointment ->
                deliver(APPOINTMENTS, donation(appointment, scene.forgotten, 3, LATER.plusSeconds(9000))));
        assertThat(results.totals(scene.campaign.id())).isEqualTo(before);
        assertOnlyTalliesAreLeftOf(scene);
    }

    @Test
    void ninetyDaysAfterTheEndOnlyAnonymousTalliesAreLeftOfTheAppointmentsOfTheCampaign() {
        Scene scene = scene();
        campaigns.close(scene.campaign.id(), OptionalLong.of(scene.campaign.version()));
        Totals before = results.totals(scene.campaign.id());
        assertThat(before).isEqualTo(new Totals(2, 0, 2, 0, 2, 1));

        moveClockTo(NOW.plus(Duration.ofDays(90)));
        erasure.run();
        erasure.run();

        assertThat(results.totals(scene.campaign.id())).isEqualTo(before);
        assertThat(all("appointments")).as("the donation and the booking that counted").hasSize(2)
                .allSatisfy(tally -> {
                    assertThat(tally.keySet()).containsExactlyInAnyOrder("_id", "state", "invitationId", "campaignId");
                    assertThat(UUID.fromString(tally.getString("_id")).version()).isEqualTo(4);
                }).extracting(tally -> tally.getString("state")).containsExactlyInAnyOrder("DONATED", "BOOKED");
        deliver(APPOINTMENTS, donation(scene.kept, scene.other, 1, NOW.plus(Duration.ofDays(91))));
        assertThat(results.totals(scene.campaign.id())).as("frozen").isEqualTo(before);
    }

    /**
     * Two invited donors. The one to forget has a donation, a cancelled appointment and one booked before the
     * invitation; the other has one booked.
     */
    Scene scene() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));
        UUID donated = UUID.randomUUID();
        UUID cancelled = UUID.randomUUID();
        UUID older = UUID.randomUUID();
        UUID kept = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(donated, donors.get(0), 0, LATER));
        deliver(APPOINTMENTS, donation(donated, donors.get(0), 1, LATER.plusSeconds(7200)));
        deliver(APPOINTMENTS, booked(cancelled, donors.get(0), 0, LATER));
        deliver(APPOINTMENTS, cancelled(cancelled, donors.get(0), 1, LATER.plusSeconds(60)));
        deliver(APPOINTMENTS, booked(older, donors.get(0), 0, NOW.minusSeconds(3600)));
        deliver(APPOINTMENTS, booked(kept, donors.get(1), 0, LATER));
        return new Scene(campaign, donors.get(0), donors.get(1), List.of(donated, cancelled, older), kept);
    }

    record Scene(Campaign campaign, UUID forgotten, UUID other, List<UUID> appointmentsOfTheForgotten, UUID kept) {
    }

    /** One tally for the donation, the document of the other donor as it was, and nothing else. */
    private void assertOnlyTalliesAreLeftOf(Scene scene) {
        List<Document> stored = all("appointments");
        assertThat(stored).hasSize(2);
        Document other = stored.stream().filter(d -> d.getString("_id").equals(key(scene.kept))).findFirst()
                .orElseThrow();
        assertThat(other.getString("donorKey")).isEqualTo(key(scene.other));
        Document tally = stored.stream().filter(d -> d != other).findFirst().orElseThrow();
        assertThat(tally.keySet()).containsExactlyInAnyOrder("_id", "state", "invitationId", "campaignId");
        assertThat(UUID.fromString(tally.getString("_id")).version()).as("a random id").isEqualTo(4);
        assertThat(tally.getString("state")).isEqualTo("DONATED");
        for (Document document : stored) {
            assertThat(document.toJson()).doesNotContain(key(scene.forgotten));
            scene.appointmentsOfTheForgotten.forEach(appointment ->
                    assertThat(document.toJson()).doesNotContain(key(appointment)));
        }
    }

    private void revoke(UUID donor, String purpose) {
        ObjectNode payload = JSON.createObjectNode().put("donorId", donor.toString()).put("purpose", purpose)
                .put("revokedAt", "2090-03-04T15:00:00Z");
        deliver("campaigns.donors", new Envelope(UUID.randomUUID(), "donors.consent.revoked", donor.toString(), 7,
                Instant.now(), 1, "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload));
    }

    private Envelope booked(UUID appointment, UUID donor, long version, Instant at) {
        return event(BOOKED, appointment, version, at, place(appointment, donor));
    }

    private Envelope cancelled(UUID appointment, UUID donor, long version, Instant at) {
        return event(CANCELLED, appointment, version, at, place(appointment, donor).put("reason", "DONOR"));
    }

    private Envelope donation(UUID appointment, UUID donor, long version, Instant at) {
        ObjectNode payload = JSON.createObjectNode().put("donationId", UUID.randomUUID().toString())
                .put("appointmentId", appointment.toString()).put("donorId", donor.toString())
                .put("pointId", POINT.toString()).put("donatedAt", at.toString()).put("date", "2090-03-10");
        return event(DONATION, appointment, version, at, payload);
    }

    private static ObjectNode place(UUID appointment, UUID donor) {
        return JSON.createObjectNode().put("appointmentId", appointment.toString()).put("donorId", donor.toString())
                .put("slotId", UUID.randomUUID().toString()).put("pointId", POINT.toString()).put("date", "2090-03-10");
    }

    private static Envelope event(String type, UUID appointment, long version, Instant at, ObjectNode payload) {
        return new Envelope(UUID.randomUUID(), type, appointment.toString(), version, at, 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-appointments", payload);
    }
}
