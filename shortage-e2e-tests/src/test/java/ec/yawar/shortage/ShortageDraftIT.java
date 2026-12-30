package ec.yawar.shortage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * From fictitious demand to a draft that waits for a person (YAW-423), with the real ms-analytics and ms-campaigns:
 * the forecast is trained on the fictitious data, ms-analytics publishes the shortages it expects with
 * {@code demo: true}, and ms-campaigns opens a draft that it does not launch, although here it is told to launch
 * alone whatever it may. A shortage of real data, sent by the test, is the control: that one it does launch.
 *
 * <p>ms-donors is not here. The test answers "how many donors" in its place.
 */
class ShortageDraftIT {

    private static final Duration PATIENCE = Duration.ofSeconds(60);
    /** Three methods on 32 series of three years take seconds; the rest is the start of the queue. */
    private static final Duration TRAINED = Duration.ofMinutes(3);
    private static final Duration POLL = Duration.ofMillis(500);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String EVENTS = "yawar.events";
    private static final String COMMANDS = "yawar.commands";
    private static final String SHORTAGE = "analytics.shortage.predicted";
    /** The blood type of the control. A shortage of the fictitious data for it finds a campaign already open. */
    private static final String CONTROL = "AB_NEG";
    private static final int DONORS = 3;

    record Answer(int status, JsonNode body) {
    }

    @Test
    void aShortageForecastOnFictitiousDemandOpensADraftThatOnlyAPersonLaunches() throws Exception {
        try (Connection connection = ShortageStack.broker().newConnection(); Channel channel = connection.createChannel()) {
            String shortages = listen(channel, EVENTS, SHORTAGE);
            String questions = listen(channel, COMMANDS, "donors.resolve-audience");

            // The control: a shortage of real data. Once it knows there are three donors, the service launches it.
            ObjectNode real = shortage(CONTROL, false);
            publish(channel, EVENTS, real);
            JsonNode control = awaitCampaign(campaign -> CONTROL.equals(campaign.path("bloodType").asString()));
            assertThat(control.path("demo").asBoolean()).isFalse();
            answerTheCount(channel, questions, CONTROL);
            awaitStatus(control, "ACTIVE");

            // The command wrote the fictitious demand before the service started: an administrator trains on it.
            JsonNode run = train();
            assertThat(run.path("status").asString()).as("the run: %s", run).isEqualTo("SUCCEEDED");
            assertThat(run.path("outcome").asString()).isEqualTo("PROMOTED");
            assertThat(run.path("dataset").asString()).isEqualTo("DEMO");

            // ms-analytics tells everybody which blood types will run short, and that the figures are fictitious.
            String controlId = real.path("eventId").asString();
            List<JsonNode> published = new ArrayList<>();
            await().atMost(PATIENCE).pollInterval(POLL).until(() -> {
                collect(channel, shortages, controlId, published);
                return !published.isEmpty();
            });

            // ms-campaigns opens a draft for one of them and asks how many donors there are.
            JsonNode draft = awaitCampaign(campaign -> campaign.path("demo").asBoolean());
            collect(channel, shortages, controlId, published);
            assertThat(published).allSatisfy(envelope -> {
                assertThat(envelope.path("eventType").asString()).isEqualTo(SHORTAGE);
                assertThat(envelope.path("producer").asString()).isEqualTo("ms-analytics");
                assertThat(envelope.path("payload").path("demo").isBoolean()).isTrue();
                assertThat(envelope.path("payload").path("demo").asBoolean()).as("demo: %s", envelope).isTrue();
                assertThat(envelope.path("payload").path("dataset").asString()).isEqualTo("DEMO");
                assertThat(envelope.toString()).doesNotContain("donorId").doesNotContain("userId");
            });

            assertThat(draft.path("origin").asString()).isEqualTo("SHORTAGE_FORECAST");
            assertThat(draft.path("status").asString()).isEqualTo("DRAFT");
            assertThat(published).as("the draft answers a published shortage")
                    .anySatisfy(envelope -> assertThat(envelope.path("payload").path("bloodType").asString())
                            .isEqualTo(draft.path("bloodType").asString()));

            // The number arrives. The control was launched at this very step; this one only becomes READY.
            answerTheCount(channel, questions, draft.path("bloodType").asString());
            JsonNode ready = awaitStatus(draft, "READY");
            assertThat(ready.path("audience").path("total").asInt()).isEqualTo(DONORS);
            assertThat(ready.path("launchedAt").isNull()).as("launched alone: %s", ready).isTrue();
            assertThat(get("/api/v1/campaigns/" + control.path("id").asString()).body().path("status").asString())
                    .as("the control, with the same number of donors").isEqualTo("ACTIVE");

            // A person of recruitment can launch it.
            Answer launched = launch(ready);
            assertThat(launched.status()).as("launch: %s", launched.body()).isEqualTo(202);
            assertThat(launched.body().path("status").asString()).isEqualTo("ACTIVE");
            assertThat(launched.body().path("demo").asBoolean()).isTrue();
        }
    }

    // --- the broker ------------------------------------------------------------------------------------------------

    /** A queue of the test that receives a copy of what is published with that key. */
    private static String listen(Channel channel, String exchange, String key) throws Exception {
        String queue = channel.queueDeclare().getQueue();
        channel.queueBind(queue, exchange, key);
        return queue;
    }

    /** Adds what arrived at the queue since the last look, but for the message the test itself sent. */
    private static void collect(Channel channel, String queue, String ownEventId, List<JsonNode> into) throws Exception {
        for (GetResponse next = channel.basicGet(queue, true); next != null; next = channel.basicGet(queue, true)) {
            JsonNode envelope = JSON.readTree(next.getBody());
            if (!ownEventId.equals(envelope.path("eventId").asString())) {
                into.add(envelope);
            }
        }
    }

    private static void publish(Channel channel, String exchange, ObjectNode envelope) throws Exception {
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder().contentType("application/json")
                .messageId(envelope.path("eventId").asString()).deliveryMode(2).build();
        channel.basicPublish(exchange, envelope.path("eventType").asString(), properties, JSON.writeValueAsBytes(envelope));
    }

    /** What ms-donors would do: reads the question about that blood type and answers with a number, never with people. */
    private static void answerTheCount(Channel channel, String questions, String bloodType) throws Exception {
        String[] audienceId = new String[1];
        await().atMost(PATIENCE).pollInterval(POLL).until(() -> {
            for (GetResponse next = channel.basicGet(questions, true); next != null; next = channel.basicGet(questions, true)) {
                JsonNode payload = JSON.readTree(next.getBody()).path("payload");
                if ("COUNT".equals(payload.path("mode").asString()) && bloodType.equals(payload.path("bloodType").asString())) {
                    audienceId[0] = payload.path("audienceId").asString();
                    return true;
                }
            }
            return false;
        });
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", audienceId[0]);
        payload.put("mode", "COUNT");
        payload.put("total", DONORS);
        publish(channel, COMMANDS, envelope("campaigns.audience-resolved", audienceId[0], "ms-donors", payload));
    }

    private static ObjectNode shortage(String bloodType, boolean demo) {
        String week = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).toString();
        ObjectNode payload = JSON.createObjectNode();
        payload.put("bloodType", bloodType);
        payload.put("component", "RBC");
        payload.put("weekStart", week);
        payload.put("forecastDemand", 31.5);
        payload.put("low", 24.0);
        payload.put("high", 40.2);
        payload.put("availableUnits", 12);
        payload.put("modelVersion", 1);
        payload.put("dataset", demo ? "DEMO" : "REAL");
        payload.put("demo", demo);
        return envelope(SHORTAGE, bloodType + ":RBC:" + week, "ms-analytics", payload);
    }

    private static ObjectNode envelope(String type, String aggregateId, String producer, JsonNode payload) {
        ObjectNode envelope = JSON.createObjectNode();
        envelope.put("eventId", UUID.randomUUID().toString());
        envelope.put("eventType", type);
        envelope.put("aggregateId", aggregateId);
        envelope.put("aggregateVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("schemaVersion", 1);
        envelope.put("correlationId", "shortage-e2e-" + UUID.randomUUID());
        envelope.putNull("causationId");
        envelope.putNull("traceparent");
        envelope.put("producer", producer);
        envelope.set("payload", payload);
        return envelope;
    }

    // --- ms-analytics ----------------------------------------------------------------------------------------------

    /** Asks for a training on the fictitious data and waits for its end. */
    private static JsonNode train() throws Exception {
        String administrator = ShortageStack.token("administrator");
        HttpRequest request = HttpRequest.newBuilder(URI.create(ShortageStack.url(ShortageStack.ANALYTICS)
                        + "/api/v1/analytics/models/train"))
                .header("Authorization", "Bearer " + administrator).header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString("{\"dataset\":\"DEMO\"}")).build();
        HttpResponse<String> accepted = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(accepted.statusCode()).as("train: %s", accepted.body()).isEqualTo(202);
        String path = "/api/v1/analytics/models/runs/" + JSON.readTree(accepted.body()).path("id").asString();
        return await().atMost(TRAINED).pollInterval(POLL).until(
                () -> call(ShortageStack.ANALYTICS, administrator, "GET", path, null).body(),
                run -> List.of("SUCCEEDED", "FAILED").contains(run.path("status").asString()));
    }

    // --- ms-campaigns ----------------------------------------------------------------------------------------------

    private static JsonNode awaitCampaign(Predicate<JsonNode> wanted) {
        return await().atMost(PATIENCE).pollInterval(POLL).until(() -> {
            for (JsonNode campaign : get("/api/v1/campaigns?page=0&size=50").body().path("items")) {
                if (wanted.test(campaign)) {
                    return campaign;
                }
            }
            return null;
        }, found -> found != null);
    }

    private static JsonNode awaitStatus(JsonNode campaign, String status) {
        String path = "/api/v1/campaigns/" + campaign.path("id").asString();
        return await().atMost(PATIENCE).pollInterval(POLL)
                .until(() -> get(path).body(), seen -> status.equals(seen.path("status").asString()));
    }

    private static Answer launch(JsonNode campaign) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(ShortageStack.url(ShortageStack.CAMPAIGNS)
                        + "/api/v1/campaigns/" + campaign.path("id").asString() + "/launch"))
                .header("Authorization", "Bearer " + ShortageStack.token("recruitment"))
                .header("If-Match", "\"" + campaign.path("version").asLong() + "\"")
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), JSON.readTree(response.body()));
    }

    private static Answer get(String path) throws Exception {
        return call(ShortageStack.CAMPAIGNS, ShortageStack.token("recruitment"), "GET", path, null);
    }

    private static Answer call(org.testcontainers.containers.GenericContainer<?> service, String token, String method,
                               String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ShortageStack.url(service) + path))
                .header("Authorization", "Bearer " + token);
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body()));
    }
}
