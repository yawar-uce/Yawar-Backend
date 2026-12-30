package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.infrastructure.messaging.ResolveAudienceConsumer;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.BaseConsumer;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The command donors.resolve-audience from the message to the outbox (YAW-407), with the real consumer, its inbox and
 * its transaction. {@link #deliver} hands the message to the consumer in this JVM; one test goes through RabbitMQ.
 * Every test asks for a preferred point of its own, so the donors of other tests are never in its answer.
 */
@ExtendWith(OutputCaptureExtension.class)
class ResolveAudienceConsumerIT extends AbstractAudienceIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ANSWER = "campaigns.audience-resolved";
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Autowired EnvelopeCodec codec;
    @Autowired List<BaseConsumer> consumers;
    @Autowired RabbitTemplate rabbit;
    @Autowired MeterRegistry meters;

    private final UUID point = UUID.randomUUID();

    @Test
    void aCountLeavesOneAnswerWithTheNumberAlone() {
        invitable(point, BloodType.B_NEGATIVE, 3);
        invitable(point, BloodType.B_POSITIVE, 2);
        Envelope command = command("COUNT", "B_NEG", point);

        deliver(command);

        assertThat(answers(command)).singleElement().satisfies(row -> {
            assertThat(row.get("exchange")).isEqualTo("yawar.commands");
            assertThat(row.get("routing_key")).isEqualTo(ANSWER);
            assertThat(row.get("aggregate_type")).isEqualTo("audience");
            assertThat(JSON.readTree((String) row.get("payload"))).isEqualTo(JSON.readTree(
                    "{\"audienceId\":\"" + command.aggregateId() + "\",\"mode\":\"COUNT\",\"total\":3}"));
            assertThat(JsonPath.<String>read((String) row.get("trace_context"), "$.causationId"))
                    .isEqualTo(command.eventId().toString());
            // A number names nobody: it stays in the conversation of the command.
            assertThat(JsonPath.<String>read((String) row.get("trace_context"), "$.correlationId"))
                    .isEqualTo(command.correlationId());
        });
    }

    @Test
    void thePagesOfALaunchStartAConversationOfTheirOwnAndNameNoCause() {
        invitable(point, BloodType.AB_NEGATIVE, 450);
        Envelope first = command("LAUNCH", "AB_NEG", point);
        Envelope second = command("LAUNCH", "AB_NEG", point);

        deliver(first);
        deliver(second);

        // Each page holds donor ids. If it kept the correlation id of the launch, or named the command as its cause,
        // whoever reads the ledger of events could join those donors to the blood type of the campaign.
        List<Map<String, Object>> pages = answers(first);
        assertThat(pages).hasSize(3);
        List<String> correlations = pages.stream()
                .map(row -> JsonPath.<String>read((String) row.get("trace_context"), "$.correlationId")).toList();
        assertThat(correlations).allSatisfy(correlation -> assertThat(correlation).isNotBlank()
                .isNotEqualTo(first.correlationId()).isNotEqualTo(first.eventId().toString())
                .isNotEqualTo(first.aggregateId()));
        assertThat(pages).allSatisfy(row -> assertThat(
                JsonPath.<String>read((String) row.get("trace_context"), "$.causationId")).isNull());
        // The pages of one answer belong together; another launch is another conversation.
        assertThat(correlations).containsOnly(correlations.get(0));
        assertThat(answers(second)).allSatisfy(row -> assertThat(
                JsonPath.<String>read((String) row.get("trace_context"), "$.correlationId"))
                .isNotEqualTo(correlations.get(0)).isNotEqualTo(second.correlationId()));
    }

    @Test
    void theVersionOfAPageIsItsNumberPlusOne() {
        invitable(point, BloodType.AB_POSITIVE, 450);
        Envelope launch = command("LAUNCH", "AB_POS", point);
        Envelope count = command("COUNT", "AB_POS", point);

        deliver(launch);
        deliver(count);

        assertThat(answers(launch)).extracting(row -> ((Number) row.get("aggregate_version")).intValue())
                .containsExactly(1, 2, 3);
        assertThat(answers(count)).extracting(row -> ((Number) row.get("aggregate_version")).intValue())
                .containsExactly(1);
    }

    @Test
    void aLaunchLeavesTheIdsInPagesThatFitTheContract() {
        List<UUID> donors = invitable(point, BloodType.A_NEGATIVE, 450);
        Envelope command = command("LAUNCH", "A_NEG", point);

        deliver(command);

        List<JsonNode> pages = payloads(command);
        assertThat(pages).hasSize(3);
        assertThat(pages).extracting(p -> p.get("page").asInt()).containsExactly(0, 1, 2);
        assertThat(pages).allSatisfy(p -> {
            assertThat(p.get("total").asInt()).isEqualTo(450);
            assertThat(p.get("pages").asInt()).isEqualTo(3);
            assertThat(fitsTheContract(p)).isEmpty();
        });
        assertThat(ids(pages)).containsExactlyInAnyOrderElementsOf(donors);
    }

    @Test
    void aLaunchWithNobodyLeavesOnePageWithoutIds() {
        invitable(point, BloodType.A_POSITIVE, 2);
        Envelope command = command("LAUNCH", "O_NEG", point);

        deliver(command);

        assertThat(payloads(command)).singleElement().satisfies(p -> {
            assertThat(p).isEqualTo(JSON.readTree("{\"audienceId\":\"" + command.aggregateId()
                    + "\",\"mode\":\"LAUNCH\",\"total\":0,\"page\":0,\"pages\":1,\"donorIds\":[]}"));
            assertThat(fitsTheContract(p)).isEmpty();
        });
    }

    @Test
    void aCommandDeliveredAgainAndAtTheSameTimeIsAnsweredOnce() throws Exception {
        invitable(point, BloodType.O_POSITIVE, 250);
        Envelope command = command("LAUNCH", "O_POS", point);

        deliver(command);
        deliver(command);
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<Boolean>> running = IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                start.await();
                deliver(command);
                return true;
            })).toList();
            start.countDown();
            for (Future<Boolean> one : running) {
                one.get();
            }
        }

        assertThat(payloads(command)).hasSize(2);
        assertThat(inboxRows(command)).isEqualTo(1);
    }

    @Test
    void fiveThousandDonorsAreAnsweredInTwentyFivePagesWithEveryDonorOnce() {
        List<UUID> donors = invitable(point, BloodType.O_POSITIVE, 5000);
        invitable(point, BloodType.O_NEGATIVE, 700);
        Envelope command = command("LAUNCH", "O_POS", point);

        deliver(command);

        List<JsonNode> pages = payloads(command);
        assertThat(pages).hasSize(25).allSatisfy(p -> assertThat(p.get("donorIds")).hasSize(200));
        assertThat(new HashSet<>(ids(pages))).hasSize(5000).containsAll(donors);
    }

    @Test
    void aRowThatCannotBeDecryptedIsLeftOutAndCountedInAMetric() {
        List<UUID> donors = invitable(point, BloodType.AB_POSITIVE, 4);
        jdbc.sql("UPDATE donor SET blood_type_key_id = 'a-key-that-is-gone' WHERE id = ?").param(donors.get(1)).update();
        double before = unreadable();
        Envelope command = command("COUNT", "AB_POS", point);

        try {
            deliver(command);

            assertThat(payloads(command)).singleElement().satisfies(p -> assertThat(p.get("total").asInt()).isEqualTo(3));
            assertThat(unreadable() - before).isEqualTo(1.0);
        } finally {
            remove(donors.get(1));
        }
    }

    @Test
    void aCommandThatDoesNotFitIsDeadLetteredAtOnceAndAnswersNothing() {
        invitable(point, BloodType.O_NEGATIVE);
        Envelope command = command("COUNT", "O-", point);

        deliver(command);

        assertThat(payloads(command)).isEmpty();
        assertThat(inboxRows(command)).isZero();
        await().atMost(PATIENCE).until(() -> {
            Message dead = rabbit.receive("donors.commands.dlq", 500);
            return dead != null && command.eventId().toString().equals(dead.getMessageProperties().getMessageId())
                    && Long.valueOf(1).equals(((Number) dead.getMessageProperties().getHeader("x-yawar-attempts"))
                    .longValue());
        });
    }

    @Test
    void theBloodTypeIsInNoLogLine(CapturedOutput output) {
        invitable(point, BloodType.AB_NEGATIVE, 3);
        Envelope count = command("COUNT", "AB_NEG", point);
        Envelope launch = command("LAUNCH", "AB_NEG", point);
        Envelope wrong = command("PREVIEW", "AB_NEG", point);

        deliver(count);
        deliver(launch);
        deliver(launch);
        deliver(wrong);

        assertThat(payloads(launch)).hasSize(1);
        // What the consumer says about these commands is there, and it never names the type.
        assertThat(output.getAll()).contains(count.eventId().toString(), wrong.eventId().toString())
                .doesNotContain("AB_NEG", "AB_NEGATIVE", "AB-", "bloodType");
    }

    @Test
    void aCommandPublishedToTheExchangeIsAnsweredByWhicheverConsumerReadsIt() {
        invitable(point, BloodType.B_POSITIVE, 2);
        Envelope command = command("COUNT", "B_POS", point);

        rabbit.send("yawar.commands", "donors.resolve-audience", message(command));

        await().atMost(PATIENCE).until(() -> !payloads(command).isEmpty());
        assertThat(payloads(command)).singleElement().satisfies(p -> assertThat(p.get("total").asInt()).isEqualTo(2));
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    /** The command as ms-campaigns sends it; the audience id is new for every command. */
    private Envelope command(String mode, String bloodType, UUID pointId) {
        UUID audience = UUID.randomUUID();
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", audience.toString());
        payload.put("mode", mode);
        payload.put("bloodType", bloodType);
        payload.put("pointId", pointId.toString());
        return new Envelope(UUID.randomUUID(), "donors.resolve-audience", audience.toString(), 1, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-campaigns", payload);
    }

    private Message message(Envelope envelope) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setMessageId(envelope.eventId().toString());
        return new Message(codec.write(envelope), props);
    }

    private void deliver(Envelope envelope) {
        consumers.stream().filter(c -> ResolveAudienceConsumer.QUEUE_NAME.equals(c.queue())).findFirst().orElseThrow()
                .onMessage(message(envelope));
    }

    private List<Map<String, Object>> answers(Envelope command) {
        return jdbc.sql("SELECT exchange, routing_key, aggregate_type, aggregate_version, payload::text AS payload, "
                        + "trace_context::text AS trace_context FROM outbox WHERE aggregate_id = ? AND event_type = ? "
                        + "ORDER BY coalesce((payload->>'page')::int, 0)")
                .params(command.aggregateId(), ANSWER).query().listOfRows();
    }

    private List<JsonNode> payloads(Envelope command) {
        return answers(command).stream().map(row -> JSON.readTree((String) row.get("payload"))).toList();
    }

    private static List<UUID> ids(List<JsonNode> pages) {
        return pages.stream().flatMap(p -> p.get("donorIds").valueStream()).map(n -> UUID.fromString(n.asString()))
                .toList();
    }

    private long inboxRows(Envelope command) {
        return jdbc.sql("SELECT count(*) FROM inbox WHERE event_id = ? AND consumer = 'donors.commands'")
                .param(command.eventId()).query(Long.class).single();
    }

    private double unreadable() {
        var counter = meters.find(ResolveAudienceConsumer.UNREADABLE_METRIC).counter();
        return counter == null ? 0 : counter.count();
    }

    /** Errors of the payload against the AudienceResolved schema of docs/asyncapi/ms-campaigns.yaml. */
    private static List<?> fitsTheContract(JsonNode payload) {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.DOCS.resolve("asyncapi/ms-campaigns.yaml"));
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        ObjectNode root = ((ObjectNode) asyncApi.at("/components/schemas/AudienceResolved")).deepCopy();
        root.set("components", asyncApi.get("components"));
        return registry.getSchema(root).validate(payload);
    }
}
