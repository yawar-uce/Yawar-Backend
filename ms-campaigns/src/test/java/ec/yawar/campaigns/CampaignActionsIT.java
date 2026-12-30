package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.domain.CloseReason;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * What staff does with a campaign that exists: edit it, ask for its number again, launch it, cancel it and close it.
 * Every write but the recount names the version it changes (If-Match), and what the status does not allow is a 409
 * that says from where to where.
 */
class CampaignActionsIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final Instant LATER = NOW.plus(Duration.ofHours(2));

    @Autowired CampaignStore store;

    // --- edit ------------------------------------------------------------------------------------------------------

    @Test
    void put_withTheSameTypeAndPoint_keepsTheStatusAndTheNumber() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);

        MockHttpServletResponse response = send(put(path(ready)).with(role("recruitment")).header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("O_NEG", POINT.toString(), "COMMUNITY_INVITATION", 30)));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("ETag")).isEqualTo("\"3\"");
        JsonNode campaign = json(response);
        assertThat(campaign.path("status").asString()).isEqualTo("READY");
        assertThat(campaign.path("templateId").asString()).isEqualTo("COMMUNITY_INVITATION");
        assertThat(campaign.path("durationDays").asInt()).isEqualTo(30);
        assertThat(campaign.path("audience").path("total").asInt()).isEqualTo(42);
        assertThat(campaign.path("version").asLong()).isEqualTo(3);
        assertThat(store.find(ready.id()).orElseThrow().templateId()).isEqualTo("COMMUNITY_INVITATION");
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    @Test
    void put_withAnotherTypeOrPoint_goesBackToDraftAndAsksForTheNumberAgain() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);

        MockHttpServletResponse response = send(put(path(ready)).with(role("administrator"))
                .header("If-Match", "\"2\"").contentType(MediaType.APPLICATION_JSON)
                .content("{\"bloodType\": \"A_POS\", \"templateId\": \"URGENT_NEED\"}"));

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode campaign = json(response);
        assertThat(campaign.path("status").asString()).isEqualTo("DRAFT");
        assertThat(campaign.path("bloodType").asString()).isEqualTo("A_POS");
        assertThat(campaign.path("pointId").isNull()).isTrue();
        // Absent: the duration does not change.
        assertThat(campaign.path("durationDays").asInt()).isEqualTo(14);
        assertThat(campaign.path("audience")).isEqualTo(JSON.readTree(
                "{\"status\": \"PENDING\", \"total\": null, \"masked\": false, \"countedAt\": null}"));
        Campaign stored = store.find(ready.id()).orElseThrow();
        assertThat(outbox("donors.resolve-audience")).singleElement().isEqualTo(JSON.readTree("""
                {"audienceId": "%s", "mode": "COUNT", "bloodType": "A_POS", "pointId": null}
                """.formatted(stored.audience().requestId())));
    }

    @Test
    void put_onACampaignThatWasLaunchedOrFinished_is409() throws Exception {
        for (Campaign campaign : List.of(active(BloodType.O_NEG), closed(BloodType.O_POS), cancelled(BloodType.A_NEG))) {
            MockHttpServletResponse response = send(put(path(campaign)).with(role("recruitment"))
                    .header("If-Match", etag(campaign)).contentType(MediaType.APPLICATION_JSON)
                    .content(body(campaign.bloodType().name(), POINT.toString(), "COMMUNITY_INVITATION", 30)));

            assertTransitionRefused(response, campaign.status(), CampaignStatus.DRAFT);
            assertThat(store.find(campaign.id())).contains(campaign);
        }
    }

    @Test
    void put_toTheTypeAndPointOfAnotherOpenCampaign_is409WithThatOne() throws Exception {
        Campaign other = ready(BloodType.O_NEG, POINT, 42);
        Campaign mine = ready(BloodType.A_POS, POINT, 7);

        MockHttpServletResponse response = send(put(path(mine)).with(role("recruitment")).header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON).content(body("O_NEG", POINT.toString(), "URGENT_NEED", 14)));

        JsonNode problem = assertProblem(response, 409, "campaign-already-open", "Ya hay una campaña abierta",
                "Ya existe una campaña abierta para ese tipo de sangre y ese punto.");
        assertThat(problem.path("campaignId").asString()).isEqualTo(other.id().toString());
        assertThat(store.find(mine.id())).contains(mine);
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    @Test
    void put_withInvalidData_is400() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);

        assertInvalid(send(put(path(ready)).with(role("recruitment")).header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON).content("{}")), "bloodType", "templateId");
        assertInvalid(send(put(path(ready)).with(role("recruitment")).header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("O_NEG", POINT.toString(), "FREE_TEXT", 14))), "templateId");
        assertInvalid(send(put(path(ready)).with(role("recruitment")).header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("O_NEG", POINT.toString(), "URGENT_NEED", 61))), "durationDays");
        assertInvalid(send(put("/api/v1/campaigns/not-a-uuid").with(role("recruitment")).header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body("O_NEG", POINT.toString(), "URGENT_NEED", 14))), "id");
        assertThat(store.find(ready.id())).contains(ready);
    }

    // --- If-Match --------------------------------------------------------------------------------------------------

    @Test
    void aWriteWithoutIfMatch_is428_andWithAnotherVersion_is412() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);
        String body = body("O_NEG", POINT.toString(), "COMMUNITY_INVITATION", 30);
        List<MockHttpServletRequestBuilder> writes = List.of(
                put(path(ready)).contentType(MediaType.APPLICATION_JSON).content(body),
                post(path(ready) + "/launch"), post(path(ready) + "/cancel"), post(path(ready) + "/close"));

        for (MockHttpServletRequestBuilder write : writes) {
            assertProblem(send(write.with(role("recruitment"))), 428, "if-match-required", "Falta If-Match",
                    "Envía en If-Match la versión que estás editando.");
        }
        // An older version, a newer one, and values that are not exactly "<digits>".
        for (String other : new String[] {"\"1\"", "\"3\"", "2", "W/\"2\"", "*", "\"two\"", "\"2\", \"3\"", "\"-2\""}) {
            for (MockHttpServletRequestBuilder write : List.of(
                    put(path(ready)).contentType(MediaType.APPLICATION_JSON).content(body),
                    post(path(ready) + "/launch"), post(path(ready) + "/cancel"), post(path(ready) + "/close"))) {
                assertProblem(send(write.with(role("recruitment")).header("If-Match", other)), 412, "stale-campaign",
                        "La campaña cambió",
                        "La campaña cambió mientras la veías. Vuelve a cargarla e intenta de nuevo.");
            }
        }
        assertThat(store.find(ready.id())).contains(ready);
        assertThat(outboxDocuments("campaigns.campaign.launched")).isEmpty();
    }

    @Test
    void aWriteToACampaignThatDoesNotExist_is404() throws Exception {
        String unknown = "/api/v1/campaigns/" + UUID.randomUUID();
        for (MockHttpServletRequestBuilder write : List.of(
                put(unknown).header("If-Match", "\"1\"").contentType(MediaType.APPLICATION_JSON)
                        .content(body("O_NEG", POINT.toString(), "URGENT_NEED", 14)),
                post(unknown + "/audience"), post(unknown + "/launch").header("If-Match", "\"1\""),
                post(unknown + "/cancel").header("If-Match", "\"1\""),
                post(unknown + "/close").header("If-Match", "\"1\""))) {
            assertProblem(send(write.with(role("recruitment"))), 404, "campaign-not-found", "Campaña no encontrada",
                    "No encontramos esa campaña.");
        }
    }

    // --- ask for the number again ----------------------------------------------------------------------------------

    @Test
    void audience_onAReadyCampaign_answers202InDraftAndAsksAgain() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);

        MockHttpServletResponse response = send(post(path(ready) + "/audience").with(role("recruitment")));

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader("ETag")).isEqualTo("\"3\"");
        JsonNode campaign = json(response);
        assertThat(campaign.path("status").asString()).isEqualTo("DRAFT");
        assertThat(campaign.path("audience").path("status").asString()).isEqualTo("PENDING");
        assertThat(campaign.path("audience").path("total").isNull()).isTrue();
        Campaign stored = store.find(ready.id()).orElseThrow();
        assertThat(stored.audience().requestId()).isNotNull();
        assertThat(outbox("donors.resolve-audience")).singleElement().isEqualTo(JSON.readTree("""
                {"audienceId": "%s", "mode": "COUNT", "bloodType": "O_NEG", "pointId": "%s"}
                """.formatted(stored.audience().requestId(), POINT)));
    }

    @Test
    void audience_whileACountIsPending_changesNothing() throws Exception {
        Campaign draft = draft(BloodType.O_NEG, POINT);

        MockHttpServletResponse response = send(post(path(draft) + "/audience").with(role("administrator")));

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
        assertThat(json(response).path("status").asString()).isEqualTo("DRAFT");
        assertThat(store.find(draft.id())).contains(draft);
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    @Test
    void audience_onACampaignThatWasLaunchedOrFinished_is409() throws Exception {
        for (Campaign campaign : List.of(active(BloodType.O_NEG), closed(BloodType.O_POS), cancelled(BloodType.A_NEG))) {
            assertTransitionRefused(send(post(path(campaign) + "/audience").with(role("recruitment"))),
                    campaign.status(), CampaignStatus.DRAFT);
        }
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    // --- launch ----------------------------------------------------------------------------------------------------

    @Test
    void launch_makesItActive_tellsEverybody_andAsksWhoToInvite() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);
        moveClockTo(LATER);

        MockHttpServletResponse response = send(post(path(ready) + "/launch").with(role("recruitment"))
                .header("If-Match", "\"2\""));

        assertThat(response.getStatus()).isEqualTo(202);
        assertThat(response.getHeader("ETag")).isEqualTo("\"3\"");
        JsonNode campaign = json(response);
        assertThat(campaign.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(campaign.path("launchedAt").asString()).isEqualTo("2090-03-04T17:00:00Z");
        assertThat(campaign.path("closesAt").asString()).isEqualTo("2090-03-18T17:00:00Z");
        assertThat(campaign.path("audience").path("total").asInt()).isEqualTo(42);
        assertThat(campaign.path("version").asLong()).isEqualTo(3);
        Campaign stored = store.find(ready.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo(CampaignStatus.ACTIVE);

        Document event = outboxDocuments("campaigns.campaign.launched").get(0);
        assertThat(outboxDocuments("campaigns.campaign.launched")).hasSize(1);
        assertThat(event.getString("exchange")).isEqualTo("yawar.events");
        assertThat(event.getString("routingKey")).isEqualTo("campaigns.campaign.launched");
        assertThat(event.getString("aggregateId")).isEqualTo(ready.id().toString());
        assertThat(((Number) event.get("aggregateVersion")).longValue()).isEqualTo(3);
        assertThat(JSON.readTree(event.getString("payload"))).isEqualTo(JSON.readTree("""
                {"campaignId": "%s", "origin": "MANUAL", "demo": false, "bloodType": "O_NEG", "pointId": "%s",
                 "templateId": "URGENT_NEED", "templateVersion": 1, "launchedAt": "2090-03-04T17:00:00Z",
                 "closesAt": "2090-03-18T17:00:00Z"}
                """.formatted(ready.id(), POINT)));
        // Who to invite is asked again, with a question of its own.
        UUID launchQuestion = stored.audience().requestId();
        assertThat(launchQuestion).isNotNull().isNotEqualTo(ready.audience().requestId());
        assertThat(outbox("donors.resolve-audience")).singleElement().isEqualTo(JSON.readTree("""
                {"audienceId": "%s", "mode": "LAUNCH", "bloodType": "O_NEG", "pointId": "%s"}
                """.formatted(launchQuestion, POINT)));
        assertThat(outboxDocuments("donors.resolve-audience").get(0).getString("payload"))
                .doesNotContain(ready.id().toString());
    }

    @Test
    void launch_aSecondClickWithTheSameVersion_is412AndSendsNothingTwice() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);
        assertThat(send(post(path(ready) + "/launch").with(role("recruitment")).header("If-Match", "\"2\""))
                .getStatus()).isEqualTo(202);

        MockHttpServletResponse again = send(post(path(ready) + "/launch").with(role("recruitment"))
                .header("If-Match", "\"2\""));

        assertProblem(again, 412, "stale-campaign", "La campaña cambió",
                "La campaña cambió mientras la veías. Vuelve a cargarla e intenta de nuevo.");
        assertThat(outboxDocuments("campaigns.campaign.launched")).hasSize(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
        // And with the new version it is a campaign that was already launched.
        assertTransitionRefused(send(post(path(ready) + "/launch").with(role("recruitment"))
                .header("If-Match", "\"3\"")), CampaignStatus.ACTIVE, CampaignStatus.ACTIVE);
        assertThat(outboxDocuments("campaigns.campaign.launched")).hasSize(1);
    }

    @Test
    void launch_ofTwoSimultaneousClicksOneLaunches() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);
        CyclicBarrier together = new CyclicBarrier(6);
        List<Callable<Integer>> clicks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            clicks.add(() -> {
                together.await();
                return send(post(path(ready) + "/launch").with(role("recruitment")).header("If-Match", "\"2\""))
                        .getStatus();
            });
        }
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            for (Future<Integer> future : pool.invokeAll(clicks)) {
                statuses.add(future.get());
            }
        }

        assertThat(statuses).filteredOn(status -> status == 202).hasSize(1);
        assertThat(statuses).filteredOn(status -> status != 202).hasSize(5).containsAnyOf(409, 412)
                .allMatch(status -> status == 409 || status == 412);
        assertThat(outboxDocuments("campaigns.campaign.launched")).hasSize(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
        assertThat(store.find(ready.id()).orElseThrow().version()).isEqualTo(3);
    }

    @Test
    void launch_ofADraft_is409_andWithNobodyToInvite_is409WithItsOwnCode() throws Exception {
        Campaign draft = draft(BloodType.O_NEG, POINT);
        Campaign nobody = ready(BloodType.A_POS, POINT, 0);

        assertTransitionRefused(send(post(path(draft) + "/launch").with(role("recruitment"))
                .header("If-Match", "\"1\"")), CampaignStatus.DRAFT, CampaignStatus.ACTIVE);
        JsonNode problem = assertProblem(send(post(path(nobody) + "/launch").with(role("recruitment"))
                        .header("If-Match", "\"2\"")),
                409, "campaign-without-recipients", "Campaña sin destinatarios",
                "Por ahora no hay donantes a quienes invitar con esta campaña.");
        assertThat(problem.path("instance").asString()).isEqualTo(path(nobody) + "/launch");

        assertThat(store.find(draft.id())).contains(draft);
        assertThat(store.find(nobody.id())).contains(nobody);
        assertThat(outboxDocuments("campaigns.campaign.launched")).isEmpty();
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    // --- cancel ----------------------------------------------------------------------------------------------------

    @Test
    void cancel_worksFromDraftReadyAndActive() throws Exception {
        moveClockTo(LATER);
        for (Campaign open : List.of(draft(BloodType.O_NEG, POINT), ready(BloodType.O_POS, POINT, 9),
                active(BloodType.A_NEG))) {
            MockHttpServletResponse response = send(post(path(open) + "/cancel").with(role("administrator"))
                    .header("If-Match", etag(open)));

            assertThat(response.getStatus()).as(open.status().name()).isEqualTo(200);
            assertThat(response.getHeader("ETag")).isEqualTo("\"" + (open.version() + 1) + "\"");
            JsonNode campaign = json(response);
            assertThat(campaign.path("status").asString()).isEqualTo("CANCELLED");
            assertThat(campaign.path("cancelledAt").asString()).isEqualTo("2090-03-04T17:00:00Z");
            assertThat(campaign.path("closeReason").isNull()).isTrue();
            assertThat(store.find(open.id()).orElseThrow().status()).isEqualTo(CampaignStatus.CANCELLED);
        }
        assertThat(outboxDocuments("campaigns.campaign.closed")).isEmpty();
    }

    @Test
    void cancel_ofAFinishedCampaign_is409() throws Exception {
        Campaign closed = closed(BloodType.O_NEG);
        Campaign cancelled = cancelled(BloodType.O_POS);

        JsonNode problem = assertTransitionRefused(send(post(path(closed) + "/cancel").with(role("recruitment"))
                .header("If-Match", etag(closed))), CampaignStatus.CLOSED, CampaignStatus.CANCELLED);
        assertThat(problem.path("detail").asString()).isEqualTo("La campaña no puede pasar de CLOSED a CANCELLED.");
        assertTransitionRefused(send(post(path(cancelled) + "/cancel").with(role("recruitment"))
                .header("If-Match", etag(cancelled))), CampaignStatus.CANCELLED, CampaignStatus.CANCELLED);
        assertThat(store.find(closed.id())).contains(closed);
    }

    // --- close -----------------------------------------------------------------------------------------------------

    @Test
    void close_endsAnActiveCampaignByHand_andPublishesIt() throws Exception {
        Campaign active = active(BloodType.O_NEG);
        moveClockTo(LATER);

        MockHttpServletResponse response = send(post(path(active) + "/close").with(role("recruitment"))
                .header("If-Match", "\"3\""));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("ETag")).isEqualTo("\"4\"");
        JsonNode campaign = json(response);
        assertThat(campaign.path("status").asString()).isEqualTo("CLOSED");
        assertThat(campaign.path("closeReason").asString()).isEqualTo("MANUAL");
        assertThat(campaign.path("closedAt").asString()).isEqualTo("2090-03-04T17:00:00Z");
        assertThat(campaign.path("cancelledAt").isNull()).isTrue();
        Document event = outboxDocuments("campaigns.campaign.closed").get(0);
        assertThat(outboxDocuments("campaigns.campaign.closed")).hasSize(1);
        assertThat(event.getString("exchange")).isEqualTo("yawar.events");
        assertThat(event.getString("aggregateId")).isEqualTo(active.id().toString());
        assertThat(((Number) event.get("aggregateVersion")).longValue()).isEqualTo(4);
        assertThat(JSON.readTree(event.getString("payload"))).isEqualTo(JSON.readTree("""
                {"campaignId": "%s", "origin": "MANUAL", "demo": false, "bloodType": "O_NEG", "pointId": "%s",
                 "launchedAt": "2090-03-04T15:00:00Z", "closedAt": "2090-03-04T17:00:00Z", "closeReason": "MANUAL",
                 "totals": {"invited": {"value": 0, "masked": false}, "appointments": {"value": 0, "masked": false},
                            "donations": {"value": 0, "masked": false}}}
                """.formatted(active.id(), POINT)));
    }

    @Test
    void close_ofACampaignThatIsNotActive_is409() throws Exception {
        for (Campaign campaign : List.of(draft(BloodType.O_NEG, POINT), ready(BloodType.O_POS, POINT, 9),
                closed(BloodType.A_NEG), cancelled(BloodType.A_POS))) {
            assertTransitionRefused(send(post(path(campaign) + "/close").with(role("recruitment"))
                    .header("If-Match", etag(campaign))), campaign.status(), CampaignStatus.CLOSED);
            assertThat(store.find(campaign.id())).contains(campaign);
        }
        assertThat(outboxDocuments("campaigns.campaign.closed")).isEmpty();
    }

    // --- who may write ---------------------------------------------------------------------------------------------

    @Test
    void onlyRecruitmentAndAdministratorsWrite() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, 42);
        for (String refused : new String[] {"auditor", "donor", "logistics", "hospital", "agent", null}) {
            for (MockHttpServletRequestBuilder write : List.of(
                    put(path(ready)).header("If-Match", "\"2\"").contentType(MediaType.APPLICATION_JSON)
                            .content(body("O_NEG", POINT.toString(), "COMMUNITY_INVITATION", 30)),
                    post(path(ready) + "/audience"), post(path(ready) + "/launch").header("If-Match", "\"2\""),
                    post(path(ready) + "/cancel").header("If-Match", "\"2\""),
                    post(path(ready) + "/close").header("If-Match", "\"2\""))) {
                MockHttpServletResponse response = send(refused == null ? write : write.with(role(refused)));
                assertThat(response.getStatus()).as(String.valueOf(refused)).isEqualTo(refused == null ? 401 : 403);
            }
        }
        assertThat(store.find(ready.id())).contains(ready);
        assertThat(mongo.getCollection("outbox").countDocuments()).isZero();

        // And the two roles that may: here, the administrator cancels.
        assertThat(send(post(path(ready) + "/cancel").with(role("administrator")).header("If-Match", "\"2\""))
                .getStatus()).isEqualTo(200);
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private static String path(Campaign campaign) {
        return "/api/v1/campaigns/" + campaign.id();
    }

    private static String etag(Campaign campaign) {
        return "\"" + campaign.version() + "\"";
    }

    private static String body(String bloodType, String pointId, String templateId, int durationDays) {
        return "{\"bloodType\": \"%s\", \"pointId\": \"%s\", \"templateId\": \"%s\", \"durationDays\": %d}"
                .formatted(bloodType, pointId, templateId, durationDays);
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private static JsonNode json(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    /** Version 1. */
    private Campaign draft(BloodType type, UUID pointId) {
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, pointId, TEMPLATE, 14), null, UUID.randomUUID(), NOW);
        store.insert(draft);
        return draft;
    }

    /** Version 2. */
    private Campaign ready(BloodType type, UUID pointId, int total) {
        Campaign draft = draft(type, pointId);
        Campaign ready = draft.counted(draft.audience().requestId(), total, NOW);
        store.update(ready);
        return ready;
    }

    /** Version 3, launched at NOW for 14 days. */
    private Campaign active(BloodType type) {
        Campaign active = ready(type, POINT, 42).launch(TEMPLATE, UUID.randomUUID(), NOW);
        store.update(active);
        return active;
    }

    private Campaign closed(BloodType type) {
        Campaign closed = active(type).close(CloseReason.EXPIRED, NOW);
        store.update(closed);
        return closed;
    }

    private Campaign cancelled(BloodType type) {
        Campaign cancelled = draft(type, POINT).cancel(NOW);
        store.update(cancelled);
        return cancelled;
    }

    private static JsonNode assertTransitionRefused(MockHttpServletResponse response, CampaignStatus from,
                                                    CampaignStatus to) throws Exception {
        JsonNode problem = assertProblem(response, 409, "invalid-campaign-transition", "Cambio de estado no permitido",
                "La campaña no puede pasar de " + from + " a " + to + ".");
        assertThat(problem.path("from").asString()).isEqualTo(from.name());
        assertThat(problem.path("to").asString()).isEqualTo(to.name());
        return problem;
    }

    private static JsonNode assertProblem(MockHttpServletResponse response, int status, String code, String title,
                                          String detail) throws Exception {
        assertThat(response.getStatus()).as(code).isEqualTo(status);
        assertThat(response.getContentType()).as(code).startsWith("application/problem+json");
        JsonNode problem = json(response);
        assertThat(problem.path("type").asString()).isEqualTo("https://yawar.ec/problems/" + code);
        assertThat(problem.path("title").asString()).isEqualTo(title);
        assertThat(problem.path("detail").asString()).isEqualTo(detail);
        assertThat(problem.path("status").asInt()).isEqualTo(status);
        return problem;
    }

    private static void assertInvalid(MockHttpServletResponse response, String... fields) throws Exception {
        JsonNode problem = assertProblem(response, 400, "invalid-request", "Datos no válidos",
                "Revisa los datos enviados.");
        List<String> named = new ArrayList<>();
        problem.path("fields").forEach(field -> named.add(field.asString()));
        assertThat(named).containsExactly(fields);
    }
}
