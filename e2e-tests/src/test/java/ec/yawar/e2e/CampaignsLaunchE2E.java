package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * ms-campaigns through the API Gateway (YAW-412): who may use it, that a launched campaign invites a donor who agreed to
 * receive communications, and that the ledger of ms-traceability cannot join that donor with the campaign.
 *
 * <p>ms-campaigns is an optional compose profile ({@code make up PROFILE="platform notifications traceability
 * campaigns"}). Without it the route answers 503 and the tests are skipped, unless {@code E2E_REQUIRE_CAMPAIGNS=true}
 * makes its absence a failure. No message leaves the machine: the mail server is Mailpit and there is no Telegram bot.
 * {@code MAILPIT_URL=none} leaves the mail out.
 */
@ExtendWith(E2eEnvironment.class)
class CampaignsLaunchE2E {

    private static final String BASE = "/api/v1/campaigns";
    private static final String TEMPLATES = BASE + "/templates";
    private static final String UNSUBSCRIBE = "/api/v1/notifications/campaigns/unsubscribe";
    private static final String SETTINGS = "/api/v1/notifications/settings";
    private static final String LEDGER = "/api/v1/traceability/events";
    /** The rarest type: the fewest donors of other runs in the audience. */
    private static final String BLOOD_TYPE = "AB_NEG";
    private static final String BLOOD_TYPE_OF_DONORS = "AB-";
    private static final boolean REQUIRED = "true".equals(System.getenv("E2E_REQUIRE_CAMPAIGNS"));
    private static final boolean LEDGER_REQUIRED = "true".equals(System.getenv("E2E_REQUIRE_TRACEABILITY"));
    /** After a start the gateway may still be learning where the service is (Eureka); a run without it goes on soon. */
    private static final Duration REACHABLE = Duration.ofSeconds(REQUIRED ? 120 : 10);
    private static final Duration ARRIVES = Duration.ofSeconds(90);
    /** Under the limit of 60 requests a minute per user. */
    private static final Duration POLL = Duration.ofSeconds(2);

    @BeforeAll
    static void requireCampaigns(E2eEnvironment.Stack stack) {
        String staff = stack.recruitment().token();
        int[] last = {-1};
        try {
            await().atMost(REACHABLE).pollInterval(POLL).until(() -> {
                last[0] = get(stack, staff, TEMPLATES).statusCode();
                // Anything but "not there yet" ends the wait: a 401 or a 403 is a failure, not a reason to skip.
                return last[0] != 503;
            });
        } catch (ConditionTimeoutException e) {
            String reason = "ms-campaigns is not reachable through the gateway (GET " + TEMPLATES + " answered "
                    + last[0] + "): start the compose profile campaigns";
            if (REQUIRED) {
                throw new IllegalStateException(reason, e);
            }
            Assumptions.abort(reason);
        }
        assertThat(last[0]).as("GET %s as recruitment", TEMPLATES).isEqualTo(200);
    }

    @Test
    void e2e_campaigns_withoutTokenIs401_andOnlyTheStaffOfCampaignsGetsIn(E2eEnvironment.Stack stack) {
        String auditor = stack.newStaff("auditor").token();
        String body = draft(templateId(stack));

        assertAll(
                () -> assertThat(given().baseUri(stack.gateway()).get(BASE).statusCode()).as("list, no token").isEqualTo(401),
                () -> assertThat(given().baseUri(stack.gateway()).contentType(ContentType.JSON).body(body).post(BASE)
                        .statusCode()).as("create, no token").isEqualTo(401),
                () -> assertThat(get(stack, stack.newDonor().token(), BASE).statusCode()).as("donor").isEqualTo(403),
                () -> assertThat(get(stack, stack.newLogistics().token(), BASE).statusCode()).as("logistics").isEqualTo(403),
                () -> assertThat(get(stack, stack.noDonorToken, BASE).statusCode()).as("no role").isEqualTo(403),
                () -> assertThat(get(stack, auditor, BASE).statusCode()).as("auditor reads").isEqualTo(200),
                () -> assertThat(create(stack, auditor, body).statusCode()).as("auditor creates").isEqualTo(403),
                () -> assertThat(get(stack, stack.recruitment().token(), BASE).statusCode()).as("recruitment").isEqualTo(200));
    }

    @Test
    void e2e_campaigns_theLinkOfTheMailNeedsNoToken_andAnswersTheSameToAMadeUpCode(E2eEnvironment.Stack stack) {
        Response res = given().baseUri(stack.gateway()).contentType(ContentType.JSON)
                .body(Map.of("code", "made-up-" + UUID.randomUUID())).post(UNSUBSCRIBE);
        if (res.statusCode() == 503 && !"true".equals(System.getenv("E2E_REQUIRE_NOTIFICATIONS"))) {
            Assumptions.abort("ms-notifications is not reachable: start the compose profile notifications");
        }

        assertThat(res.statusCode()).as("unsubscribe without a token: %s", res.asString()).isEqualTo(204);
        assertThat(res.header("Cache-Control")).contains("no-store");
    }

    @Test
    void e2e_campaigns_aLaunchInvitesTheDonor_andTheLedgerCannotJoinThemWithTheCampaign(E2eEnvironment.Stack stack) {
        String staff = stack.recruitment().token();
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        String donorId = invitableDonor(stack, donor, staff);

        String campaignId = open(stack, staff, draft(templateId(stack)));
        try {
            // The number of donors who could be invited arrives from ms-donors over RabbitMQ: never who they are.
            Response ready = await().atMost(ARRIVES).pollInterval(POLL).until(() -> get(stack, staff, BASE + "/" + campaignId),
                    seen -> seen.statusCode() == 200 && "READY".equals(seen.path("status")));
            assertThat(ready.<Integer>path("audience.total")).as("donors who could be invited").isPositive();
            assertThat(ready.asString()).doesNotContain(donorId).doesNotContain(donor.email);

            Response launched = given().baseUri(stack.gateway()).auth().oauth2(staff).header("If-Match", ready.header("ETag"))
                    .post(BASE + "/" + campaignId + "/launch");
            assertThat(launched.statusCode()).as("launch: %s", launched.asString()).isEqualTo(202);

            // Every invitation has its outcome once none is pending: it went out, or it did not and the totals say so.
            Response results = await().atMost(ARRIVES).pollInterval(POLL)
                    .until(() -> get(stack, staff, BASE + "/" + campaignId + "/results"), seen -> seen.statusCode() == 200
                            && seen.path("recipients.value") != null && seen.<Integer>path("recipients.value") >= 1
                            && Integer.valueOf(0).equals(seen.path("pending.value")));
            assertThat(results.<Integer>path("invited.value")).as("invitations that went out: %s", results.asString())
                    .isPositive();
            assertThat(results.asString()).doesNotContain(donorId).doesNotContain(donor.email);
            String mailpit = ColdChainConfig.fromEnvironment().mailpitUrl();
            if (mailpit != null) {
                assertThat(new MailpitClient(mailpit).countTo(donor.email)).as("mails to the donor").isEqualTo(1);
            }

            // An auditor reads the results, and a small number only as "a few".
            String auditor = stack.newStaff("auditor").token();
            Response masked = get(stack, auditor, BASE + "/" + campaignId + "/results");
            assertThat(masked.statusCode()).isEqualTo(200);
            if (results.<Integer>path("invited.value") < 5) {
                assertThat(masked.<Boolean>path("invited.masked")).isTrue();
                assertThat(masked.<Integer>path("invited.value")).isNull();
            }

            assertTheLedgerCannotJoin(stack, auditor, campaignId, donorId, donor);
        } finally {
            end(stack, staff, campaignId);
        }
    }

    /**
     * What the ledger keeps of the campaign and of the donor shares nothing: no id of one in an event of the other and no
     * conversation ({@code correlationId}) in common. The ledger keeps no {@code causationId}.
     */
    private static void assertTheLedgerCannotJoin(E2eEnvironment.Stack stack, String auditor, String campaignId,
                                                  String donorId, E2eEnvironment.Stack.Account donor) {
        Response first = get(stack, auditor, LEDGER + "?aggregateId=" + campaignId);
        if (first.statusCode() == 503 && !LEDGER_REQUIRED) {
            Assumptions.abort("The invitation was sent, but the ledger was not read: start the compose profile traceability");
        }
        Response ofCampaign = await().atMost(ARRIVES).pollInterval(POLL)
                .until(() -> get(stack, auditor, LEDGER + "?aggregateId=" + campaignId), seen -> seen.statusCode() == 200
                        && seen.<List<String>>path("items.eventType").contains("campaigns.campaign.launched"));
        assertThat(ofCampaign.asString()).as("the events of the campaign name no donor")
                .doesNotContain(donorId).doesNotContain(donor.id).doesNotContain(donor.email).doesNotContain("donorId");

        Response ofDonor = get(stack, auditor, LEDGER + "?aggregateId=" + donorId + "&size=50");
        assertThat(ofDonor.statusCode()).isEqualTo(200);
        assertThat(ofDonor.<List<String>>path("items.eventType")).contains("donors.donor.registered");
        assertThat(ofDonor.asString()).as("the events of the donor name no campaign").doesNotContain(campaignId);
        assertThat(ofDonor.<List<String>>path("items.correlationId")).as("no conversation in common")
                .doesNotContainAnyElementsOf(ofCampaign.<List<String>>path("items.correlationId"));
        assertThat(ofDonor.asString() + ofCampaign.asString()).doesNotContain("causationId");
    }

    /** A donor who can be invited: profile complete, communications accepted, blood type confirmed by the staff. */
    private static String invitableDonor(E2eEnvironment.Stack stack, E2eEnvironment.Stack.Account donor, String staff) {
        Response me = get(stack, donor.token(), "/api/v1/donors/me");
        assertThat(me.statusCode()).as("register the donor").isEqualTo(200);
        String donorId = me.path("id");
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("birthDate", "1990-05-15");
        profile.put("sex", "FEMALE");
        Response saved = given().baseUri(stack.gateway()).auth().oauth2(donor.token()).contentType(ContentType.JSON)
                .header("If-Match", me.header("ETag")).body(profile).put("/api/v1/donors/me");
        assertThat(saved.statusCode()).as("save the profile: %s", saved.asString()).isEqualTo(200);
        Response consent = given().baseUri(stack.gateway()).auth().oauth2(donor.token()).contentType(ContentType.JSON)
                .body(Map.of("purpose", "COMMUNICATIONS", "granted", true)).post("/api/v1/donors/me/consents");
        assertThat(consent.statusCode()).as("accept communications: %s", consent.asString()).isEqualTo(200);
        Response type = given().baseUri(stack.gateway()).auth().oauth2(staff).contentType(ContentType.JSON)
                .body(Map.of("bloodType", BLOOD_TYPE_OF_DONORS)).put("/api/v1/donors/" + donorId + "/blood-type");
        assertThat(type.statusCode()).as("confirm the blood type: %s", type.asString()).isEqualTo(204);
        // ms-notifications takes the verified address from the token of the donor, the first time they open the app:
        // without it an invitation has nowhere to go and ends as not sent.
        Response known = await().atMost(ARRIVES).pollInterval(POLL)
                .until(() -> get(stack, donor.token(), SETTINGS), seen -> seen.statusCode() == 200 || seen.statusCode() == 503);
        if (known.statusCode() == 503 && !"true".equals(System.getenv("E2E_REQUIRE_NOTIFICATIONS"))) {
            Assumptions.abort("ms-notifications is not reachable: start the compose profile notifications");
        }
        assertThat(known.statusCode()).as("the donor opens their settings: %s", known.asString()).isEqualTo(200);
        return donorId;
    }

    /** Creates the draft. One campaign may be open per blood type: what an earlier run left is ended first. */
    private static String open(E2eEnvironment.Stack stack, String staff, String body) {
        Response created = create(stack, staff, body);
        if (created.statusCode() == 409 && "campaign-already-open".equals(AppointmentsApi.problemCode(created))) {
            end(stack, staff, created.path("campaignId"));
            created = create(stack, staff, body);
        }
        assertThat(created.statusCode()).as("create the campaign: %s", created.asString()).isEqualTo(201);
        return created.path("id");
    }

    /** Closes an active campaign and cancels one that was not launched, so the next run can open its own. */
    private static void end(E2eEnvironment.Stack stack, String staff, String campaignId) {
        Response now = get(stack, staff, BASE + "/" + campaignId);
        assertThat(now.statusCode()).as("read the campaign to end it").isEqualTo(200);
        String status = now.path("status");
        if ("CLOSED".equals(status) || "CANCELLED".equals(status)) {
            return;
        }
        String action = "ACTIVE".equals(status) ? "/close" : "/cancel";
        Response ended = given().baseUri(stack.gateway()).auth().oauth2(staff).header("If-Match", now.header("ETag"))
                .post(BASE + "/" + campaignId + action);
        assertThat(ended.statusCode()).as("%s a campaign that is %s: %s", action, status, ended.asString()).isEqualTo(200);
    }

    private static String templateId(E2eEnvironment.Stack stack) {
        Response templates = get(stack, stack.recruitment().token(), TEMPLATES);
        assertThat(templates.statusCode()).isEqualTo(200);
        return templates.path("items[0].id");
    }

    private static String draft(String templateId) {
        return "{\"bloodType\":\"" + BLOOD_TYPE + "\",\"templateId\":\"" + templateId + "\",\"durationDays\":7}";
    }

    private static Response create(E2eEnvironment.Stack stack, String token, String body) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).contentType(ContentType.JSON)
                .header("Idempotency-Key", UUID.randomUUID().toString()).body(body).post(BASE);
    }

    private static Response get(E2eEnvironment.Stack stack, String token, String path) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).get(path);
    }
}
