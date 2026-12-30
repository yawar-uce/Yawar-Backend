package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.campaigns.application.CampaignService;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /api/v1/campaigns/{id}/results} (YAW-411): totals only, never a donor. Recruitment gets the numbers; the
 * auditor, the administrator and whoever reads {@code campaigns.campaign.closed} get no number between 1 and 4.
 */
class CampaignResultsIT extends ResultTests {

    private static final String APPOINTMENTS = "campaigns.appointments";
    private static final List<String> MEMBERS = List.of("campaignId", "status", "recipients", "pending", "invited",
            "notSent", "appointments", "donations", "updatedAt");

    @Autowired CampaignService campaigns;

    @Test
    void recruitmentGetsTheNumbers() throws Exception {
        Campaign campaign = nineRecipientsSixInvitedThreeAppointmentsOneDonation();
        moveClockTo(NOW.plus(Duration.ofHours(3)));

        JsonNode results = results(campaign.id(), "recruitment");

        assertThat(results.propertyNames()).containsExactlyInAnyOrderElementsOf(MEMBERS);
        assertThat(results.path("campaignId").asString()).isEqualTo(campaign.id().toString());
        assertThat(results.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(Instant.parse(results.path("updatedAt").asString())).isEqualTo(NOW.plus(Duration.ofHours(3)));
        assertTotal(results, "recipients", 9);
        assertTotal(results, "pending", 1);
        assertTotal(results, "invited", 6);
        assertTotal(results, "notSent", 2);
        assertTotal(results, "appointments", 3);
        assertTotal(results, "donations", 1);
    }

    /** Both read the donors in the ledger of ms-traceability: a number that small would tell them who came. */
    @ParameterizedTest
    @ValueSource(strings = {"auditor", "administrator"})
    void whoReadsTheLedgerGetsNoNumberBetweenOneAndFour(String role) throws Exception {
        Campaign campaign = nineRecipientsSixInvitedThreeAppointmentsOneDonation();

        JsonNode results = results(campaign.id(), role);

        assertThat(results.propertyNames()).containsExactlyInAnyOrderElementsOf(MEMBERS);
        assertTotal(results, "recipients", 9);
        assertMasked(results, "pending");
        assertTotal(results, "invited", 6);
        assertMasked(results, "notSent");
        assertMasked(results, "appointments");
        assertMasked(results, "donations");
    }

    @Test
    void forTheAuditorNobodyIsZeroAndFiveIsFive() throws Exception {
        List<UUID> donors = donors(5);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));

        JsonNode results = results(campaign.id(), "auditor");

        assertTotal(results, "recipients", 5);
        assertTotal(results, "pending", 0);
        assertTotal(results, "invited", 5);
        assertTotal(results, "notSent", 0);
        assertTotal(results, "appointments", 0);
        assertTotal(results, "donations", 0);
    }

    /** With several roles the strictest rule wins: recruitment does not undo what the other role must not learn. */
    @ParameterizedTest
    @ValueSource(strings = {"recruitment,administrator", "recruitment,auditor", "administrator,auditor",
            "recruitment,administrator,auditor"})
    void withSeveralRolesTheStrictestRuleWins(String roles) throws Exception {
        Campaign campaign = nineRecipientsSixInvitedThreeAppointmentsOneDonation();

        MockHttpServletResponse response = send(get("/api/v1/campaigns/" + campaign.id() + "/results")
                .with(roles(roles.split(","))));

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode results = JSON.readTree(response.getContentAsString());
        assertTotal(results, "recipients", 9);
        assertMasked(results, "appointments");
        assertMasked(results, "donations");
    }

    @Test
    void beforeTheLaunchEveryTotalIsZero() throws Exception {
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(BloodType.B_NEG, POINT, TEMPLATE, 14), null, UUID.randomUUID(), clock.instant());
        store.insert(draft);

        JsonNode results = results(draft.id(), "auditor");

        assertThat(results.path("status").asString()).isEqualTo("DRAFT");
        for (String total : List.of("recipients", "pending", "invited", "notSent", "appointments", "donations")) {
            assertTotal(results, total, 0);
        }
    }

    @Test
    void theAnswerSaysNothingOfWhoWasInvited() throws Exception {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        // Both ids of each invitation, while the one that travels is still there.
        List<String> invitationIds = donors.stream().flatMap(donor -> Stream.of(storedId(campaign, donor),
                invitationId(campaign, donor).toString())).toList();
        donors.forEach(donor -> ended(campaign, donor, "SENT"));

        String body = send(get("/api/v1/campaigns/" + campaign.id() + "/results").with(role("recruitment")))
                .getContentAsString();

        for (UUID donor : donors) {
            assertThat(body).doesNotContain(donor.toString(), key(donor));
        }
        assertThat(body).doesNotContain(invitationIds);
    }

    @Test
    void anUnknownCampaignIs404() throws Exception {
        String unknown = "/api/v1/campaigns/" + UUID.randomUUID() + "/results";

        MockHttpServletResponse response = send(get(unknown).with(role("auditor")));

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        JsonNode problem = JSON.readTree(response.getContentAsString());
        assertThat(problem.path("type").asString()).isEqualTo("https://yawar.ec/problems/campaign-not-found");
        assertThat(problem.path("instance").asString()).isEqualTo(unknown);
    }

    @ParameterizedTest
    @ValueSource(strings = {"donor", "hospital", "logistics", "agent"})
    void nobodyElseReadsTheResults(String role) throws Exception {
        Campaign campaign = invited(BloodType.O_NEG, donors(6));
        String results = "/api/v1/campaigns/" + campaign.id() + "/results";

        assertThat(send(get(results).with(role(role))).getStatus()).isEqualTo(403);
        assertThat(send(get(results)).getStatus()).isEqualTo(401);
    }

    /** The event leaves this service: whoever reads it gets what the auditor gets. */
    @Test
    void theClosedCampaignPublishesNoNumberBetweenOneAndFour() {
        List<UUID> donors = donors(7);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));
        donors.subList(0, 3).forEach(donor -> deliver(APPOINTMENTS, booked(UUID.randomUUID(), donor)));

        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));

        List<JsonNode> closed = new ArrayList<>(outbox("campaigns.campaign.closed"));
        assertThat(closed).hasSize(1);
        JsonNode totals = closed.getFirst().path("totals");
        assertThat(totals.propertyNames()).containsExactlyInAnyOrder("invited", "appointments", "donations");
        assertTotal(totals, "invited", 7);
        assertMasked(totals, "appointments");
        assertTotal(totals, "donations", 0);
    }

    /** 9 recipients: 6 invitations went out, 2 failed, 1 is pending; 3 of the invited booked and 1 of them donated. */
    private Campaign nineRecipientsSixInvitedThreeAppointmentsOneDonation() {
        List<UUID> donors = donors(9);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.subList(0, 6).forEach(donor -> ended(campaign, donor, "SENT"));
        donors.subList(6, 8).forEach(donor -> ended(campaign, donor, "FAILED"));
        UUID given = UUID.randomUUID();
        deliver(APPOINTMENTS, booked(given, donors.get(0)));
        deliver(APPOINTMENTS, booked(UUID.randomUUID(), donors.get(1)));
        deliver(APPOINTMENTS, booked(UUID.randomUUID(), donors.get(2)));
        ObjectNode donation = JSON.createObjectNode().put("donationId", UUID.randomUUID().toString())
                .put("appointmentId", given.toString()).put("donorId", donors.get(0).toString())
                .put("pointId", POINT.toString()).put("donatedAt", "2090-03-04T17:00:00Z").put("date", "2090-03-04");
        deliver(APPOINTMENTS, new Envelope(UUID.randomUUID(), "appointments.donation.recorded", given.toString(), 1,
                NOW.plus(Duration.ofHours(2)), 1, "corr-" + UUID.randomUUID(), null, null, "ms-appointments",
                donation));
        return campaign;
    }

    private Envelope booked(UUID appointment, UUID donor) {
        ObjectNode payload = JSON.createObjectNode().put("appointmentId", appointment.toString())
                .put("donorId", donor.toString()).put("slotId", UUID.randomUUID().toString())
                .put("pointId", POINT.toString()).put("date", "2090-03-10");
        return new Envelope(UUID.randomUUID(), "appointments.appointment.booked", appointment.toString(), 0,
                NOW.plus(Duration.ofHours(1)), 1, "corr-" + UUID.randomUUID(), null, null, "ms-appointments", payload);
    }

    private JsonNode results(UUID campaignId, String role) throws Exception {
        MockHttpServletResponse response = send(get("/api/v1/campaigns/" + campaignId + "/results").with(role(role)));
        assertThat(response.getStatus()).as("results for %s", role).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/json");
        return JSON.readTree(response.getContentAsString());
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private static void assertTotal(JsonNode results, String total, int people) {
        JsonNode node = results.path(total);
        assertThat(node.propertyNames()).as(total).containsExactlyInAnyOrder("value", "masked");
        assertThat(node.path("masked").isBoolean() && !node.path("masked").asBoolean()).as("%s is given", total)
                .isTrue();
        assertThat(node.path("value").isInt()).as("%s is a number", total).isTrue();
        assertThat(node.path("value").asInt()).as(total).isEqualTo(people);
    }

    private static void assertMasked(JsonNode results, String total) {
        JsonNode node = results.path(total);
        assertThat(node.propertyNames()).as(total).containsExactlyInAnyOrder("value", "masked");
        assertThat(node.path("masked").isBoolean() && node.path("masked").asBoolean()).as("%s is masked", total)
                .isTrue();
        assertThat(node.path("value").isNull()).as("%s gives no number", total).isTrue();
    }
}
