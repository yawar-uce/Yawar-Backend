package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.donors.application.ResolveAudienceUseCase.Mode;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.infrastructure.messaging.ResolveAudienceMessage;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * V-02 for the command donors.resolve-audience (YAW-407): the message defined in docs/asyncapi/ms-campaigns.yaml and the
 * parser of ms-donors give the same verdict, and the queue is bound to the routing key of the channel.
 */
class ResolveAudienceContractIT extends AbstractDonorsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final EnvelopeCodec CODEC = new EnvelopeCodec(JSON);
    private static final Path CAMPAIGNS_CONTRACT = ContractFiles.DOCS.resolve("asyncapi/ms-campaigns.yaml");
    private static final String AUDIENCE = "c0a1b2c3-d4e5-4f6a-8b7c-9d0e1f2a3b4c";
    private static final String POINT = "9a2c7d41-5b3e-4c8f-8d10-6e7f8a9b0c12";

    @Autowired Declarables donorsCommandsQueues;

    private record Sample(String name, String payload, boolean valid) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final String ID = "\"audienceId\":\"" + AUDIENCE + "\"";
    private static final String COUNT = "\"mode\":\"COUNT\"";
    private static final String TYPE = "\"bloodType\":\"O_NEG\"";
    private static final String NO_POINT = "\"pointId\":null";

    private static String payload(String... members) {
        return "{" + String.join(",", members) + "}";
    }

    static Stream<Sample> samples() {
        return Stream.of(
                new Sample("count, every point", payload(ID, COUNT, TYPE, NO_POINT), true),
                new Sample("launch, one point", payload(ID, "\"mode\":\"LAUNCH\"", "\"bloodType\":\"AB_POS\"",
                        "\"pointId\":\"" + POINT + "\""), true),
                new Sample("no audienceId", payload(COUNT, TYPE, NO_POINT), false),
                new Sample("audienceId not a uuid", payload("\"audienceId\":\"A-1\"", COUNT, TYPE, NO_POINT), false),
                new Sample("audienceId not a string", payload("\"audienceId\":7", COUNT, TYPE, NO_POINT), false),
                new Sample("no mode", payload(ID, TYPE, NO_POINT), false),
                new Sample("unknown mode", payload(ID, "\"mode\":\"PREVIEW\"", TYPE, NO_POINT), false),
                new Sample("no bloodType", payload(ID, COUNT, NO_POINT), false),
                new Sample("bloodType as a label", payload(ID, COUNT, "\"bloodType\":\"O-\"", NO_POINT), false),
                new Sample("bloodType as ms-donors names it", payload(ID, COUNT, "\"bloodType\":\"O_NEGATIVE\"",
                        NO_POINT), false),
                new Sample("bloodType null", payload(ID, COUNT, "\"bloodType\":null", NO_POINT), false),
                new Sample("no pointId", payload(ID, COUNT, TYPE), false),
                new Sample("pointId not a uuid", payload(ID, COUNT, TYPE, "\"pointId\":\"north\""), false),
                // A member this service does not know could be a filter: answering without it would be wrong.
                new Sample("an unknown member", payload(ID, COUNT, TYPE, NO_POINT, "\"maxAge\":40"), false));
    }

    private static Envelope envelope(String eventType, int schemaVersion, JsonNode payload) {
        return new Envelope(UUID.randomUUID(), eventType, AUDIENCE, 1, Instant.parse("2027-01-11T14:00:00Z"),
                schemaVersion, "corr-1", null, null, "ms-campaigns", payload);
    }

    private static Envelope envelope(String payload) {
        return envelope(ResolveAudienceMessage.EVENT_TYPE, 1, JSON.readTree(payload));
    }

    private static List<Error> validate(JsonNode asyncApi, String pointer, JsonNode instance) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        ObjectNode root = ((ObjectNode) asyncApi.at(pointer)).deepCopy();
        root.set("components", asyncApi.get("components"));
        return registry.getSchema(root).validate(instance);
    }

    @ParameterizedTest
    @MethodSource("samples")
    void contract_resolveAudience_schemaAndConsumerGiveTheSameVerdict(Sample sample) {
        JsonNode asyncApi = ContractFiles.read(CAMPAIGNS_CONTRACT);
        Envelope envelope = envelope(sample.payload());

        List<Error> errors = validate(asyncApi, "/components/messages/ResolveAudience/payload",
                JSON.readTree(CODEC.write(envelope)));
        boolean consumerAccepts;
        try {
            consumerAccepts = ResolveAudienceMessage.from(envelope) != null;
        } catch (NonRetryableMessageException e) {
            consumerAccepts = false;
        }

        assertThat(errors.isEmpty()).as("schema verdict, errors: %s", errors).isEqualTo(sample.valid());
        assertThat(consumerAccepts).as("consumer verdict").isEqualTo(sample.valid());
    }

    @Test
    void contract_resolveAudience_theParserReadsTheMembersAndNeverEchoesThem() {
        assertThat(ResolveAudienceMessage.from(envelope(payload(ID, COUNT, TYPE, NO_POINT))))
                .isEqualTo(new ResolveAudienceMessage(UUID.fromString(AUDIENCE), Mode.COUNT, BloodType.O_NEGATIVE, null));
        assertThat(ResolveAudienceMessage.from(envelope(payload(ID, "\"mode\":\"LAUNCH\"", "\"bloodType\":\"AB_POS\"",
                "\"pointId\":\"" + POINT + "\""))))
                .isEqualTo(new ResolveAudienceMessage(UUID.fromString(AUDIENCE), Mode.LAUNCH, BloodType.AB_POSITIVE,
                        UUID.fromString(POINT)));
        // Every type of the contract has one of ms-donors.
        JsonNode types = ContractFiles.read(CAMPAIGNS_CONTRACT).at("/components/schemas/BloodType/enum");
        assertThat(types).hasSize(BloodType.values().length);
        for (JsonNode type : types) {
            assertThat(ResolveAudienceMessage.from(envelope(payload(ID, COUNT,
                    "\"bloodType\":\"" + type.asString() + "\"", NO_POINT))).bloodType().name())
                    .startsWith(type.asString());
        }

        JsonNode valid = JSON.readTree(payload(ID, COUNT, TYPE, NO_POINT));
        JsonNode unknownType = JSON.readTree(payload(ID, COUNT, "\"bloodType\":\"ZZ_NEG\"", NO_POINT));
        for (Envelope bad : List.of(
                envelope("donors.something-else", 1, valid),
                envelope(ResolveAudienceMessage.EVENT_TYPE, 2, valid),
                envelope(ResolveAudienceMessage.EVENT_TYPE, 1, JSON.readTree("[]")),
                envelope(ResolveAudienceMessage.EVENT_TYPE, 1, unknownType))) {
            assertThatThrownBy(() -> ResolveAudienceMessage.from(bad))
                    .isInstanceOf(NonRetryableMessageException.class)
                    // Neither the audience nor what was asked for: the text ends in a log and in a header.
                    .message().doesNotContain(AUDIENCE, "O_NEG", "ZZ_NEG");
        }
    }

    @Test
    void contract_resolveAudience_isConsumedFromTheQueueBoundToTheRoutingKeyOfTheChannel() {
        JsonNode campaigns = ContractFiles.read(CAMPAIGNS_CONTRACT);
        JsonNode donors = ContractFiles.read(ContractFiles.ASYNCAPI);
        String routingKey = campaigns.at("/channels/resolveAudience/address").asString();

        assertThat(routingKey).isEqualTo(ResolveAudienceMessage.EVENT_TYPE);
        assertThat(donors.at("/channels/resolveAudience/address").asString()).isEqualTo(routingKey);
        assertThat(donors.at("/channels/resolveAudience/messages/ResolveAudience/$ref").asString())
                .isEqualTo("./ms-campaigns.yaml#/components/messages/ResolveAudience");
        assertThat(donors.at("/operations/receiveResolveAudience/action").asString()).isEqualTo("receive");
        assertThat(donors.at("/channels/audienceResolved/address").asString())
                .isEqualTo(campaigns.at("/channels/audienceResolved/address").asString())
                .isEqualTo("campaigns.audience-resolved");
        assertThat(donors.at("/operations/sendAudienceResolved/action").asString()).isEqualTo("send");
        assertThat(campaigns.at("/components/messages/AudienceResolved/payload/allOf/1/properties/producer/const")
                .asString()).isEqualTo("ms-donors");
        assertThat(campaigns.at("/components/messages/AudienceResolved/x-status").asString()).isEqualTo("implemented");
        assertThat(donors.at("/info/description").asString()).contains("donors.commands", "one hour");

        List<Queue> queues = donorsCommandsQueues.getDeclarables().stream().filter(Queue.class::isInstance)
                .map(Queue.class::cast).toList();
        assertThat(queues).extracting(Queue::getName)
                .containsExactlyInAnyOrder("donors.commands", "donors.commands.retry", "donors.commands.dlq");
        assertThat(queues).allSatisfy(q -> assertThat(q.getArguments()).containsEntry("x-queue-type", "quorum"));
        assertThat(donorsCommandsQueues.getDeclarables().stream().filter(Binding.class::isInstance)
                .map(Binding.class::cast).toList())
                .singleElement().satisfies(b -> {
                    assertThat(b.getDestination()).isEqualTo("donors.commands");
                    assertThat(b.getExchange()).isEqualTo("yawar.commands");
                    assertThat(b.getRoutingKey()).isEqualTo(routingKey);
                });
    }
}
