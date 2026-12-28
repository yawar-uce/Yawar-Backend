package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignTemplates;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Creating and reading campaigns through the API, as docs/openapi/ms-campaigns.yaml says: the body of a campaign, the
 * ETag, the idempotency of the create, one open campaign per blood type and point, the list, the templates, who may
 * do what, and the fixed texts of the errors.
 */
class CampaignsApiIT extends AbstractCampaignsIT {

    private static final String POINT = "9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d";
    private static final String[] READERS = {"recruitment", "administrator", "auditor"};
    private static final String[] OUTSIDERS = {"donor", "logistics", "hospital", "agent"};

    @Autowired CampaignStore store;

    // --- create ----------------------------------------------------------------------------------------------------

    @Test
    void create_answers201WithTheDraft_itsETagAndItsLocation() throws Exception {
        MockHttpServletResponse response = create(key(), body("O_NEG", POINT, "URGENT_NEED", 21));

        assertThat(response.getStatus()).isEqualTo(201);
        JsonNode campaign = JSON.readTree(response.getContentAsString());
        String id = campaign.path("id").asString();
        assertThat(UUID.fromString(id)).isNotNull();
        assertThat(response.getHeader("ETag")).isEqualTo("\"1\"");
        assertThat(response.getHeader("Location")).isEqualTo("/api/v1/campaigns/" + id);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(campaign).isEqualTo(JSON.readTree("""
                {"id": "%s", "status": "DRAFT", "origin": "MANUAL", "demo": false, "bloodType": "O_NEG",
                 "pointId": "%s", "templateId": "URGENT_NEED", "templateVersion": 1, "durationDays": 21,
                 "forecastWeek": null,
                 "audience": {"status": "PENDING", "total": null, "masked": false, "countedAt": null},
                 "createdAt": "2090-03-04T15:00:00Z", "launchedAt": null, "closesAt": null, "closedAt": null,
                 "closeReason": null, "cancelledAt": null, "version": 1}
                """.formatted(id, POINT)));
        assertThat(store.find(UUID.fromString(id))).isPresent();
    }

    @Test
    void create_withoutPointAndDuration_isForEveryPointAndFourteenDays() throws Exception {
        MockHttpServletResponse response = create(key(), "{\"bloodType\": \"A_POS\", \"templateId\": \"URGENT_NEED\"}");

        assertThat(response.getStatus()).isEqualTo(201);
        JsonNode campaign = JSON.readTree(response.getContentAsString());
        assertThat(campaign.path("pointId").isNull()).isTrue();
        assertThat(campaign.path("durationDays").asInt()).isEqualTo(14);
        assertThat(outbox("donors.resolve-audience")).singleElement()
                .satisfies(command -> assertThat(command.path("pointId").isNull()).isTrue());
    }

    @Test
    void create_asksMsDonorsForTheNumberInTheSameTransaction() throws Exception {
        MockHttpServletResponse response = create(key(), body("O_NEG", POINT, "URGENT_NEED", 14));
        assertThat(response.getStatus()).isEqualTo(201);
        UUID id = UUID.fromString(JSON.readTree(response.getContentAsString()).path("id").asString());
        Campaign stored = store.find(id).orElseThrow();

        List<Document> commands = outboxDocuments("donors.resolve-audience");

        assertThat(commands).hasSize(1);
        Document command = commands.get(0);
        assertThat(command.getString("exchange")).isEqualTo("yawar.commands");
        assertThat(command.getString("routingKey")).isEqualTo("donors.resolve-audience");
        // Only ms-campaigns knows which campaign a question belongs to: the command names the question, not the campaign.
        assertThat(command.getString("aggregateId")).isEqualTo(stored.audience().requestId().toString())
                .isNotEqualTo(id.toString());
        assertThat(JSON.readTree(command.getString("payload"))).isEqualTo(JSON.readTree("""
                {"audienceId": "%s", "mode": "COUNT", "bloodType": "O_NEG", "pointId": "%s"}
                """.formatted(stored.audience().requestId(), POINT)));
        assertThat(command.getString("payload")).doesNotContain(id.toString());
    }

    @Test
    void theBodyOfACampaignHasExactlyTheMembersOfTheContract() throws Exception {
        JsonNode contract = YAMLMapper.builder().build().readTree(Files.readString(
                Path.of("..", "docs", "openapi", "ms-campaigns.yaml").toAbsolutePath().normalize()));
        JsonNode schemas = contract.path("components").path("schemas");

        JsonNode campaign = JSON.readTree(create(key(), body("O_NEG", POINT, "URGENT_NEED", 14)).getContentAsString());

        assertThat(new TreeSet<>(campaign.propertyNames()))
                .isEqualTo(new TreeSet<>(schemas.path("Campaign").path("properties").propertyNames())).isNotEmpty();
        assertThat(new TreeSet<>(campaign.path("audience").propertyNames()))
                .isEqualTo(new TreeSet<>(schemas.path("Audience").path("properties").propertyNames())).isNotEmpty();
        JsonNode page = JSON.readTree(mvc.perform(get("/api/v1/campaigns").with(role("auditor")))
                .andReturn().getResponse().getContentAsString());
        assertThat(new TreeSet<>(page.propertyNames()))
                .isEqualTo(new TreeSet<>(schemas.path("CampaignPage").path("properties").propertyNames())).isNotEmpty();
    }

    @Test
    void create_repeatedWithTheSameKeyAndBody_returnsTheSameCampaignAndCreatesNothing() throws Exception {
        String key = key();
        String body = body("O_NEG", POINT, "URGENT_NEED", 14);
        MockHttpServletResponse first = create(key, body);

        MockHttpServletResponse again = create(key, body);

        assertThat(again.getStatus()).isEqualTo(201);
        assertThat(JSON.readTree(again.getContentAsString())).isEqualTo(JSON.readTree(first.getContentAsString()));
        assertThat(again.getHeader("ETag")).isEqualTo("\"1\"");
        assertThat(again.getHeader("Location")).isEqualTo(first.getHeader("Location"));
        assertThat(campaigns()).isEqualTo(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
    }

    @Test
    void create_theSameKeyWithAnotherBody_is422() throws Exception {
        String key = key();
        create(key, body("O_NEG", POINT, "URGENT_NEED", 14));

        MockHttpServletResponse other = create(key, body("A_POS", POINT, "URGENT_NEED", 14));

        assertProblem(other, 422, "idempotency-key-reused", "Clave de idempotencia ya usada",
                "Esa clave ya se usó para una solicitud con otros datos.");
        assertThat(campaigns()).isEqualTo(1);
    }

    @Test
    void create_withoutAKeyOrWithABadOne_is400AndStoresNothing() throws Exception {
        String body = body("O_NEG", POINT, "URGENT_NEED", 14);

        assertProblem(send(post("/api/v1/campaigns").with(role("recruitment")).contentType(MediaType.APPLICATION_JSON)
                        .content(body)),
                400, "idempotency-key-required", "Falta Idempotency-Key",
                "Envía en Idempotency-Key una clave única para esta solicitud.");
        assertProblem(create("   ", body), 400, "idempotency-key-required", "Falta Idempotency-Key",
                "Envía en Idempotency-Key una clave única para esta solicitud.");
        for (String bad : new String[] {"short", "with space 12345", "ñandú-12345", "x".repeat(65)}) {
            assertProblem(create(bad, body), 400, "idempotency-key-invalid", "Idempotency-Key no válida",
                    "La clave debe tener de 8 a 64 letras, dígitos o los signos . _ : -");
        }
        assertThat(campaigns()).isZero();
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    @Test
    void create_withInvalidData_is400AndNamesTheMember() throws Exception {
        assertInvalid(create(key(), "{\"templateId\": \"URGENT_NEED\"}"), "bloodType");
        assertInvalid(create(key(), "{\"bloodType\": \"O_NEG\"}"), "templateId");
        assertInvalid(create(key(), body("O_NEG", POINT, "FREE_TEXT", 14)), "templateId");
        assertInvalid(create(key(), body("O_NEG", POINT, " ", 14)), "templateId");
        assertInvalid(create(key(), body("O_NEG", POINT, "X".repeat(41), 14)), "templateId");
        assertInvalid(create(key(), body("O_NEG", POINT, "URGENT_NEED", 0)), "durationDays");
        assertInvalid(create(key(), body("O_NEG", POINT, "URGENT_NEED", 61)), "durationDays");
        assertInvalid(create(key(), "{}"), "bloodType", "templateId");
        // Not JSON, a value outside an enum, an id that is not one: the body cannot be read at all.
        for (String unreadable : new String[] {"{", body("O+", POINT, "URGENT_NEED", 14),
                body("O_NEG", "not-a-uuid", "URGENT_NEED", 14)}) {
            assertProblem(create(key(), unreadable), 400, "invalid-request", "Datos no válidos",
                    "Revisa los datos enviados.");
        }
        assertThat(campaigns()).isZero();
        assertThat(outbox("donors.resolve-audience")).isEmpty();
    }

    @Test
    void create_whileAnotherIsOpenForThatTypeAndPoint_is409WithTheOpenOne() throws Exception {
        String open = JSON.readTree(create(key(), body("O_NEG", POINT, "URGENT_NEED", 14)).getContentAsString())
                .path("id").asString();

        MockHttpServletResponse second = create(key(), body("O_NEG", POINT, "COMMUNITY_INVITATION", 30));

        JsonNode problem = assertProblem(second, 409, "campaign-already-open", "Ya hay una campaña abierta",
                "Ya existe una campaña abierta para ese tipo de sangre y ese punto.");
        assertThat(problem.path("campaignId").asString()).isEqualTo(open);
        assertThat(problem.path("instance").asString()).isEqualTo("/api/v1/campaigns");
        assertThat(campaigns()).isEqualTo(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
        // Another point, every point and another type are other campaigns.
        assertThat(create(key(), body("O_NEG", UUID.randomUUID().toString(), "URGENT_NEED", 14)).getStatus())
                .isEqualTo(201);
        assertThat(create(key(), "{\"bloodType\": \"O_NEG\", \"templateId\": \"URGENT_NEED\"}").getStatus())
                .isEqualTo(201);
        assertThat(create(key(), body("O_POS", POINT, "URGENT_NEED", 14)).getStatus()).isEqualTo(201);
    }

    @Test
    void create_onceTheOpenOneIsCancelled_isAllowedAgain() throws Exception {
        Campaign first = stored(BloodType.O_NEG, UUID.fromString(POINT), NOW);
        store.update(first.cancel(NOW));

        assertThat(create(key(), body("O_NEG", POINT, "URGENT_NEED", 14)).getStatus()).isEqualTo(201);
        assertThat(campaigns()).isEqualTo(2);
    }

    @Test
    void ofManySimultaneousCreatesForTheSameTypeAndPointOneWins() throws Exception {
        int requests = 12;
        String body = body("B_NEG", POINT, "URGENT_NEED", 14);
        List<Integer> statuses = together(requests, i -> create(key(), body).getStatus());

        assertThat(statuses).filteredOn(status -> status == 201).hasSize(1);
        assertThat(statuses).filteredOn(status -> status != 201).hasSize(requests - 1).containsOnly(409);
        assertThat(campaigns()).isEqualTo(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
    }

    @Test
    void ofManySimultaneousCreatesWithTheSameKeyOneCampaignIsBorn() throws Exception {
        String key = key();
        String body = body("B_POS", POINT, "URGENT_NEED", 14);
        List<Integer> statuses = together(8, i -> create(key, body).getStatus());

        // The ones that lost the race are told to repeat (409 concurrent-change), and the repeat finds the campaign.
        assertThat(statuses).contains(201).containsOnly(201, 409);
        assertThat(campaigns()).isEqualTo(1);
        assertThat(outbox("donors.resolve-audience")).hasSize(1);
        assertThat(create(key, body).getStatus()).isEqualTo(201);
        assertThat(campaigns()).isEqualTo(1);
    }

    // --- read ------------------------------------------------------------------------------------------------------

    @Test
    void get_answersTheCampaignWithItsETag() throws Exception {
        Campaign draft = stored(BloodType.AB_POS, null, NOW);
        Campaign ready = draft.counted(draft.audience().requestId(), 42, NOW.plusSeconds(3));
        store.update(ready);

        MockHttpServletResponse response = send(get("/api/v1/campaigns/" + draft.id()).with(role("auditor")));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("ETag")).isEqualTo("\"2\"");
        JsonNode campaign = JSON.readTree(response.getContentAsString());
        assertThat(campaign.path("status").asString()).isEqualTo("READY");
        assertThat(campaign.path("audience")).isEqualTo(JSON.readTree("""
                {"status": "COUNTED", "total": 42, "masked": false, "countedAt": "2090-03-04T15:00:03Z"}
                """));
        assertThat(campaign.path("version").asLong()).isEqualTo(2);
        // The question in flight is nobody's business outside the service.
        assertThat(response.getContentAsString()).doesNotContain("requestId");
    }

    @Test
    void get_anUnknownCampaign_is404_andAnIdThatIsNotOne_is400() throws Exception {
        String unknown = "/api/v1/campaigns/" + UUID.randomUUID();
        JsonNode notFound = assertProblem(send(get(unknown).with(role("recruitment"))), 404, "campaign-not-found",
                "Campaña no encontrada", "No encontramos esa campaña.");
        assertThat(notFound.path("instance").asString()).isEqualTo(unknown);

        assertInvalid(send(get("/api/v1/campaigns/not-a-uuid").with(role("recruitment"))), "id");
    }

    @Test
    void list_isNewestFirstInPages_withItsTotals() throws Exception {
        List<String> newestFirst = new ArrayList<>();
        BloodType[] types = BloodType.values();
        for (int i = 0; i < 5; i++) {
            newestFirst.add(0, stored(types[i], null, NOW.plusSeconds(i)).id().toString());
        }

        JsonNode firstPage = JSON.readTree(send(get("/api/v1/campaigns?size=2").with(role("recruitment")))
                .getContentAsString());
        JsonNode lastPage = JSON.readTree(send(get("/api/v1/campaigns?size=2&page=2").with(role("recruitment")))
                .getContentAsString());
        JsonNode byDefault = JSON.readTree(send(get("/api/v1/campaigns").with(role("recruitment")))
                .getContentAsString());

        assertThat(ids(firstPage)).containsExactlyElementsOf(newestFirst.subList(0, 2));
        assertThat(firstPage.path("page").asInt()).isZero();
        assertThat(firstPage.path("size").asInt()).isEqualTo(2);
        assertThat(firstPage.path("totalItems").asLong()).isEqualTo(5);
        assertThat(firstPage.path("totalPages").asInt()).isEqualTo(3);
        assertThat(ids(lastPage)).containsExactlyElementsOf(newestFirst.subList(4, 5));
        assertThat(lastPage.path("page").asInt()).isEqualTo(2);
        assertThat(ids(byDefault)).containsExactlyElementsOf(newestFirst);
        assertThat(byDefault.path("size").asInt()).isEqualTo(20);
        assertThat(byDefault.path("totalPages").asInt()).isEqualTo(1);
        // Each item is a whole campaign.
        assertThat(byDefault.path("items").get(0).path("audience").path("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void list_whenThereIsNothing_isAnEmptyPage() throws Exception {
        assertThat(JSON.readTree(send(get("/api/v1/campaigns").with(role("auditor"))).getContentAsString()))
                .isEqualTo(JSON.readTree("{\"items\": [], \"page\": 0, \"size\": 20, \"totalItems\": 0, \"totalPages\": 0}"));
    }

    @Test
    void list_filtersByStatusTypeAndPoint_combined() throws Exception {
        UUID point = UUID.fromString(POINT);
        Campaign draftHere = stored(BloodType.O_NEG, point, NOW);
        Campaign cancelledHere = stored(BloodType.A_POS, point, NOW);
        store.update(cancelledHere.cancel(NOW));
        Campaign draftEverywhere = stored(BloodType.O_NEG, null, NOW);

        assertThat(ids(listed("?status=DRAFT"))).containsExactlyInAnyOrder(draftHere.id().toString(),
                draftEverywhere.id().toString());
        assertThat(ids(listed("?status=CANCELLED"))).containsExactly(cancelledHere.id().toString());
        assertThat(ids(listed("?bloodType=O_NEG"))).hasSize(2);
        assertThat(ids(listed("?pointId=" + POINT))).containsExactlyInAnyOrder(draftHere.id().toString(),
                cancelledHere.id().toString());
        assertThat(ids(listed("?status=DRAFT&bloodType=O_NEG&pointId=" + POINT)))
                .containsExactly(draftHere.id().toString());
        assertThat(listed("?status=CLOSED").path("totalItems").asLong()).isZero();
    }

    @Test
    void list_withAParameterOutOfRange_is400AndNamesIt() throws Exception {
        assertInvalid(send(get("/api/v1/campaigns?size=0").with(role("auditor"))), "size");
        assertInvalid(send(get("/api/v1/campaigns?size=51").with(role("auditor"))), "size");
        assertInvalid(send(get("/api/v1/campaigns?page=-1").with(role("auditor"))), "page");
        assertInvalid(send(get("/api/v1/campaigns?page=10001").with(role("auditor"))), "page");
        assertInvalid(send(get("/api/v1/campaigns?page=x").with(role("auditor"))), "page");
        assertInvalid(send(get("/api/v1/campaigns?status=OPEN").with(role("auditor"))), "status");
        assertInvalid(send(get("/api/v1/campaigns?bloodType=O%2B").with(role("auditor"))), "bloodType");
        assertInvalid(send(get("/api/v1/campaigns?pointId=1").with(role("auditor"))), "pointId");
        assertThat(send(get("/api/v1/campaigns?size=50&page=10000").with(role("auditor"))).getStatus()).isEqualTo(200);
    }

    @Test
    void templates_areTheFixedTextsSortedById() throws Exception {
        JsonNode templates = JSON.readTree(send(get("/api/v1/campaigns/templates").with(role("auditor")))
                .getContentAsString());

        assertThat(new TreeSet<>(templates.propertyNames())).containsExactly("items");
        List<String> ids = new ArrayList<>();
        templates.path("items").forEach(item -> ids.add(item.path("id").asString()));
        assertThat(ids).isEqualTo(CampaignTemplates.current().stream().map(t -> t.id()).toList()).hasSize(3);
        assertThat(templates.path("items").get(2)).isEqualTo(JSON.readTree("""
                {"id": "URGENT_NEED", "version": 1, "name": "Necesidad urgente",
                 "subject": "Tu donación puede ayudar esta semana",
                 "body": "Hola. En este momento necesitamos más donantes de sangre. Si puedes donar, reserva tu cita \
                en el punto de donación que prefieras. Gracias por ser parte de Yawar."}
                """));
    }

    // --- who may do what -------------------------------------------------------------------------------------------

    @Test
    void recruitmentAdministratorsAndAuditorsRead_theOthersDoNot() throws Exception {
        String one = "/api/v1/campaigns/" + stored(BloodType.O_NEG, null, NOW).id();
        for (String path : new String[] {"/api/v1/campaigns", one, "/api/v1/campaigns/templates"}) {
            for (String reader : READERS) {
                assertThat(send(get(path).with(role(reader))).getStatus()).as("%s GET %s", reader, path).isEqualTo(200);
            }
            for (String outsider : OUTSIDERS) {
                MockHttpServletResponse refused = send(get(path).with(role(outsider)));
                assertThat(refused.getStatus()).as("%s GET %s", outsider, path).isEqualTo(403);
                assertThat(refused.getContentAsString()).isEmpty();
            }
            assertThat(send(get(path)).getStatus()).as("no token GET %s", path).isEqualTo(401);
        }
    }

    @Test
    void onlyRecruitmentAndAdministratorsCreate() throws Exception {
        String body = body("O_NEG", POINT, "URGENT_NEED", 14);
        for (String refused : new String[] {"auditor", "donor", "logistics", "hospital", "agent"}) {
            assertThat(send(post("/api/v1/campaigns").with(role(refused)).header("Idempotency-Key", key())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).getStatus()).as(refused).isEqualTo(403);
        }
        assertThat(send(post("/api/v1/campaigns").header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON).content(body)).getStatus()).isEqualTo(401);
        assertThat(campaigns()).isZero();

        assertThat(send(post("/api/v1/campaigns").with(role("administrator")).header("Idempotency-Key", key())
                .contentType(MediaType.APPLICATION_JSON).content(body)).getStatus()).isEqualTo(201);
    }

    @Test
    void whatTheContractDoesNotListIsRefused() throws Exception {
        String one = "/api/v1/campaigns/" + stored(BloodType.O_NEG, null, NOW).id();

        assertThat(send(delete(one).with(role("administrator"))).getStatus()).isEqualTo(403);
        assertThat(send(delete("/api/v1/campaigns").with(role("administrator"))).getStatus()).isEqualTo(403);
        assertThat(campaigns()).isEqualTo(1);
        // A path under the campaigns that nobody serves is a 404 with its code, and a wrong body type a 415.
        assertProblem(send(get(one + "/nothing").with(role("administrator"))), 404, "not-found", "No encontrado",
                "La dirección solicitada no existe.");
        assertProblem(send(post("/api/v1/campaigns").with(role("administrator")).header("Idempotency-Key", key())
                        .contentType(MediaType.TEXT_PLAIN).content("hola")),
                415, "unsupported-media-type", "Formato no admitido",
                "Envía el cuerpo de la solicitud como application/json.");
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static String body(String bloodType, String pointId, String templateId, int durationDays) {
        return "{\"bloodType\": \"%s\", \"pointId\": \"%s\", \"templateId\": \"%s\", \"durationDays\": %d}"
                .formatted(bloodType, pointId, templateId, durationDays);
    }

    private MockHttpServletResponse create(String key, String body) throws Exception {
        return send(post("/api/v1/campaigns").with(role("recruitment")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private JsonNode listed(String query) throws Exception {
        MockHttpServletResponse response = send(get("/api/v1/campaigns" + query).with(role("auditor")));
        assertThat(response.getStatus()).as(query).isEqualTo(200);
        return JSON.readTree(response.getContentAsString());
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.path("items").forEach(item -> ids.add(item.path("id").asString()));
        return ids;
    }

    /** A draft written straight to the database. */
    private Campaign stored(BloodType type, UUID pointId, Instant createdAt) {
        Campaign campaign = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, pointId, CampaignTemplates.find("URGENT_NEED").orElseThrow(), 14), null,
                UUID.randomUUID(), createdAt);
        store.insert(campaign);
        return campaign;
    }

    private static JsonNode assertProblem(MockHttpServletResponse response, int status, String code, String title,
                                          String detail) throws Exception {
        assertThat(response.getStatus()).as(code).isEqualTo(status);
        assertThat(response.getContentType()).as(code).startsWith("application/problem+json");
        JsonNode problem = JSON.readTree(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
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

    private static <T> List<T> together(int count, ThrowingFunction<T> task) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(count);
        List<Callable<T>> tasks = IntStream.range(0, count).<Callable<T>>mapToObj(i -> () -> {
            barrier.await();
            return task.apply(i);
        }).toList();
        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
            for (Future<T> future : pool.invokeAll(tasks)) {
                results.add(future.get());
            }
        }
        return results;
    }

    @FunctionalInterface
    private interface ThrowingFunction<T> {
        T apply(int index) throws Exception;
    }
}
