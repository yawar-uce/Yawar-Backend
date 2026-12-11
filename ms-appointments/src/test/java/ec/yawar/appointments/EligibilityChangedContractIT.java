package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.appointments.infrastructure.messaging.EligibilityChangedMessage;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * V-02 for the consumed message: the EligibilityChanged defined in docs/asyncapi/ms-appointments.yaml (the contract
 * ms-donors implements in YAW-43) and the consumer agree on what is valid. Every sample is an envelope as ms-donors
 * would put it on the wire; the schema and the consumer must give the same verdict. No Spring context is needed.
 */
class EligibilityChangedContractIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final EnvelopeCodec CODEC = new EnvelopeCodec(JSON);
    private static final String DONOR = "0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10";

    private record Sample(String name, String payload, boolean valid) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static String payload(String donorField, String rest) {
        return "{" + donorField + rest + "}";
    }

    private static final String DONOR_ID = "\"donorId\":\"" + DONOR + "\"";

    static Stream<Sample> samples() {
        return Stream.of(
                new Sample("complete", payload(DONOR_ID, ",\"userId\":\"6d1f5d0e-88a1-4c8e-a3a4-2f0d9b1a7c11\","
                        + "\"eligible\":false,\"nextEligibleDate\":\"2090-07-01\",\"profileComplete\":true"), true),
                new Sample("eligible with no date", payload(DONOR_ID, ",\"userId\":\"sub-1\",\"eligible\":true,"
                        + "\"profileComplete\":false"), true),
                new Sample("anonymized donor: null subject", payload(DONOR_ID, ",\"userId\":null,"
                        + "\"eligible\":false,\"nextEligibleDate\":null,\"profileComplete\":true"), true),
                new Sample("anonymized donor: no subject", payload(DONOR_ID, ",\"eligible\":false,"
                        + "\"profileComplete\":true"), true),
                new Sample("unknown field", payload(DONOR_ID, ",\"eligible\":true,\"profileComplete\":true,"
                        + "\"bloodGroupHint\":\"x\""), true),
                new Sample("no donorId", "{\"eligible\":true,\"profileComplete\":true}", false),
                new Sample("donorId not a uuid", "{\"donorId\":\"D-1\",\"eligible\":true,\"profileComplete\":true}",
                        false),
                new Sample("no eligible", payload(DONOR_ID, ",\"profileComplete\":true"), false),
                new Sample("eligible not boolean", payload(DONOR_ID, ",\"eligible\":\"yes\",\"profileComplete\":true"),
                        false),
                new Sample("no profileComplete", payload(DONOR_ID, ",\"eligible\":true"), false),
                new Sample("date not a date", payload(DONOR_ID, ",\"eligible\":false,\"profileComplete\":true,"
                        + "\"nextEligibleDate\":\"next week\""), false),
                new Sample("blank subject", payload(DONOR_ID, ",\"userId\":\"\",\"eligible\":true,"
                        + "\"profileComplete\":true"), false));
    }

    private static Envelope envelope(String payload) {
        return new Envelope(UUID.randomUUID(), "donors.eligibility.changed", DONOR, 7,
                Instant.parse("2090-01-01T00:00:00Z"), 1, "corr-1", null, null, "ms-donors", JSON.readTree(payload));
    }

    private static JsonNode messageSchema(JsonNode asyncApi) {
        ObjectNode root = ((ObjectNode) asyncApi.at("/components/messages/EligibilityChanged/payload")).deepCopy();
        root.set("components", asyncApi.get("components"));
        return root;
    }

    private static List<Error> validate(JsonNode asyncApi, Envelope envelope) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        return registry.getSchema(messageSchema(asyncApi)).validate(JSON.readTree(CODEC.write(envelope)));
    }

    @ParameterizedTest
    @MethodSource("samples")
    void contract_eligibilityChanged_schemaAndConsumerGiveTheSameVerdict(Sample sample) {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        Envelope envelope = envelope(sample.payload());

        List<Error> errors = validate(asyncApi, envelope);
        boolean consumerAccepts;
        try {
            EligibilityChangedMessage.from(envelope);
            consumerAccepts = true;
        } catch (NonRetryableMessageException e) {
            consumerAccepts = false;
        }

        assertThat(errors.isEmpty()).as("schema verdict, errors: %s", errors).isEqualTo(sample.valid());
        assertThat(consumerAccepts).as("consumer verdict").isEqualTo(sample.valid());
    }

    @Test
    void contract_eligibilityChanged_isConsumedFromTheQueueAndRoutingKeyOfTheTopology() {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);

        assertThat(asyncApi.at("/channels/eligibilityChanged/address").asString())
                .isEqualTo(EligibilityChangedMessage.EVENT_TYPE);
        assertThat(asyncApi.at("/operations/receiveEligibilityChanged/action").asString()).isEqualTo("receive");
        assertThat(asyncApi.at("/info/description").asString()).contains("appointments.eligibility");
        assertThat(asyncApi.at("/components/messages/EligibilityChanged/payload/allOf/1/properties/producer/const")
                .asString()).isEqualTo("ms-donors");
    }
}
