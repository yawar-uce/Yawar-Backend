package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * How many donors could be invited ({@code audience.total}) is a total of the campaign too (YAW-430): it is what
 * {@code recipients} is at the launch. Who reads the donors in the ledger of ms-traceability (the auditor and the
 * administrator) gets no number between 1 and 4, in every answer that holds a campaign. Recruitment gets the number.
 */
class SmallAudienceIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();

    @Autowired CampaignStore store;

    @ParameterizedTest
    @ValueSource(strings = {"auditor", "administrator"})
    void whoReadsTheLedgerGetsNoAudienceBetweenOneAndFour(String role) throws Exception {
        Campaign ready = ready(3);

        JsonNode one = json(get(path(ready)).with(role(role)));
        JsonNode listed = json(get("/api/v1/campaigns").with(role(role))).path("items").get(0);

        for (JsonNode campaign : new JsonNode[] {one, listed}) {
            assertThat(campaign.path("id").asString()).isEqualTo(ready.id().toString());
            assertMasked(campaign);
            assertThat(campaign.path("audience").path("status").asString()).isEqualTo("COUNTED");
            assertThat(campaign.path("audience").path("countedAt").asString()).isEqualTo(NOW.toString());
        }
    }

    @Test
    void recruitmentGetsTheNumber() throws Exception {
        Campaign ready = ready(3);

        assertAudience(json(get(path(ready)).with(role("recruitment"))), 3);
        assertAudience(json(get("/api/v1/campaigns").with(role("recruitment"))).path("items").get(0), 3);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 42})
    void nobodyIsZeroAndFiveIsFive(int total) throws Exception {
        Campaign ready = ready(total);

        assertAudience(json(get(path(ready)).with(role("administrator"))), total);
        assertAudience(json(get(path(ready)).with(role("auditor"))), total);
    }

    @ParameterizedTest
    @ValueSource(strings = {"recruitment,administrator", "recruitment,auditor", "recruitment,administrator,auditor"})
    void withSeveralRolesTheStrictestRuleWins(String roles) throws Exception {
        Campaign ready = ready(4);

        assertMasked(json(get(path(ready)).with(roles(roles.split(",")))));
    }

    /** The administrator also writes: what a write answers holds the campaign, and the same rule. */
    @Test
    void whatAWriteAnswersToTheAdministratorIsMaskedToo() throws Exception {
        Campaign launched = ready(2);
        Campaign cancelled = ready(4);

        assertMasked(json(post(path(launched) + "/launch").with(role("administrator")).header("If-Match", "\"2\"")));
        assertMasked(json(post(path(cancelled) + "/cancel").with(role("administrator")).header("If-Match", "\"2\"")));

        assertAudience(json(post(path(ready(3)) + "/launch").with(role("recruitment")).header("If-Match", "\"2\"")), 3);
    }

    @Test
    void whileTheNumberIsNotKnownNothingIsMasked() throws Exception {
        Campaign draft = draft();

        JsonNode audience = json(get(path(draft)).with(role("administrator"))).path("audience");

        assertThat(audience.path("status").asString()).isEqualTo("PENDING");
        assertThat(audience.path("total").isNull()).isTrue();
        assertThat(audience.path("masked").isBoolean() && !audience.path("masked").asBoolean()).isTrue();
    }

    private static void assertMasked(JsonNode campaign) {
        JsonNode audience = campaign.path("audience");
        assertThat(audience.path("masked").isBoolean() && audience.path("masked").asBoolean())
                .as("the audience is masked: %s", audience).isTrue();
        assertThat(audience.path("total").isNull()).as("the audience gives no number: %s", audience).isTrue();
    }

    private static void assertAudience(JsonNode campaign, int total) {
        JsonNode audience = campaign.path("audience");
        assertThat(audience.path("masked").isBoolean() && !audience.path("masked").asBoolean())
                .as("the audience is given: %s", audience).isTrue();
        assertThat(audience.path("total").isInt()).as("the audience is a number: %s", audience).isTrue();
        assertThat(audience.path("total").asInt()).isEqualTo(total);
    }

    private static String path(Campaign campaign) {
        return "/api/v1/campaigns/" + campaign.id();
    }

    private JsonNode json(MockHttpServletRequestBuilder request) throws Exception {
        return JSON.readTree(mvc.perform(request).andReturn().getResponse().getContentAsString());
    }

    /** Each one at its own point: only one campaign may be open for a blood type and a point. */
    private Campaign draft() {
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(BloodType.O_NEG, UUID.randomUUID(), TEMPLATE, 14), null, UUID.randomUUID(), NOW);
        store.insert(draft);
        return draft;
    }

    /** Version 2, with that many donors who could be invited. */
    private Campaign ready(int total) {
        Campaign draft = draft();
        Campaign ready = draft.counted(draft.audience().requestId(), total, NOW);
        store.update(ready);
        return ready;
    }
}
