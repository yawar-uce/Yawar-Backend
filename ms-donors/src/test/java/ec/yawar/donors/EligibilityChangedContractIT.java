package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.donors.domain.DonorEligibility;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.EligibilityChanged;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * V-02 for donors.eligibility.changed: the messages the relay really publishes validate against the contract of this
 * service and against the one ms-appointments defines for its consumer, and the two agree field by field.
 */
class EligibilityChangedContractIT extends AbstractDonorsIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path CONSUMER_CONTRACT = ContractFiles.DOCS.resolve("asyncapi/ms-appointments.yaml");
    private static final String ME = "/api/v1/donors/me";

    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;
    @Autowired tools.jackson.databind.ObjectMapper mapper;

    private final JsonNode producer = ContractFiles.read(ContractFiles.ASYNCAPI);
    private final JsonNode consumer = ContractFiles.read(CONSUMER_CONTRACT);

    @Test
    void contract_eligibilityChangedPayloads_matchBothAsyncApiFiles() throws Exception {
        String routingKey = producer.at("/channels/eligibilityChanged/address").asString();
        Queue queue = new Queue("contract-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(new TopicExchange("yawar.events", true, false))
                .with(routingKey));

        UUID sub = UUID.randomUUID();
        String profile = mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        UUID donor = UUID.fromString(JSON.readTree(profile).get("id").asString());
        // A recent donation, as the consumer of DonationRecorded would have left it, and a profile that completes.
        LocalDate donated = LocalDate.now().minusDays(5);
        jdbc.sql("INSERT INTO last_donation (donor_id, donation_date, donation_id) VALUES (?, ?, ?)")
                .params(donor, donated, UUID.randomUUID()).update();
        mvc.perform(put(ME).with(donorToken(sub)).header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"birthDate\":\"1996-03-14\",\"sex\":\"MALE\"}"))
                .andExpect(status().isOk());

        List<JsonNode> received = eventsOf(queue.getName(), donor, 2);
        admin.deleteQueue(queue.getName());

        // The anonymized snapshot, built with the code that writes it into the outbox.
        JsonNode anonymized = envelope(donor, 9, mapper.valueToTree(
                EligibilityChanged.of(new DonorId(donor), null, DonorEligibility.NEVER, false, LocalDate.now())));
        List<JsonNode> all = new ArrayList<>(received);
        all.add(anonymized);

        for (JsonNode message : all) {
            for (JsonNode contract : List.of(producer, consumer)) {
                List<Error> errors = validate(contract, message);
                assertThat(errors).as("message %s", message).isEmpty();
            }
            assertThat(message.get("producer").asString()).isEqualTo("ms-donors");
            assertThat(message.get("eventType").asString()).isEqualTo(routingKey);
            assertThat(message.get("aggregateId").asString()).isEqualTo(donor.toString());
            assertThat(message.get("schemaVersion").asInt()).isEqualTo(1);
            assertThat(fieldNames(message.get("payload")))
                    .containsExactly("donorId", "eligible", "nextEligibleDate", "profileComplete", "userId");
        }
        JsonNode registered = received.stream().filter(m -> m.get("aggregateVersion").asInt() == 0).findFirst()
                .orElseThrow();
        JsonNode completed = received.stream().filter(m -> m.get("aggregateVersion").asInt() == 1).findFirst()
                .orElseThrow();
        assertThat(registered.at("/payload/userId").asString()).isEqualTo(sub.toString());
        assertThat(registered.at("/payload/eligible").asBoolean()).isTrue();
        assertThat(registered.at("/payload/nextEligibleDate").isNull()).isTrue();
        assertThat(completed.at("/payload/eligible").asBoolean()).isFalse();
        assertThat(completed.at("/payload/nextEligibleDate").asString()).isEqualTo(donated.plusMonths(3).toString());
        assertThat(completed.at("/payload/profileComplete").asBoolean()).isTrue();
        assertThat(anonymized.at("/payload/userId").isNull()).isTrue();
        // Nothing else about the person: no sex, birth date or blood type.
        assertThat(received.toString()).doesNotContain("MALE", "1996", "bloodType", "birthDate");
    }

    @Test
    void contract_eligibilityChangedSchemas_agreeFieldByFieldAndRejectWhatTheConsumerRejects() throws Exception {
        JsonNode produced = producer.at("/components/schemas/EligibilityChanged");
        JsonNode consumed = consumer.at("/components/schemas/EligibilityChanged");

        assertThat(fieldNames(produced.get("properties"))).isEqualTo(fieldNames(consumed.get("properties")));
        for (String field : fieldNames(consumed.get("properties"))) {
            JsonNode p = produced.at("/properties/" + field);
            JsonNode c = consumed.at("/properties/" + field);
            assertThat(p.get("type")).as("type of %s", field).isEqualTo(c.get("type"));
            assertThat(p.get("format")).as("format of %s", field).isEqualTo(c.get("format"));
            assertThat(p.get("pattern")).as("pattern of %s", field).isEqualTo(c.get("pattern"));
        }
        // What the consumer requires, the producer always writes.
        assertThat(texts(produced.get("required"))).containsAll(texts(consumed.get("required")));
        assertThat(producer.at("/operations/publishEligibilityChanged/action").asString()).isEqualTo("send");
        assertThat(consumer.at("/operations/receiveEligibilityChanged/action").asString()).isEqualTo("receive");
        assertThat(consumer.at("/channels/eligibilityChanged/address").asString())
                .isEqualTo(producer.at("/channels/eligibilityChanged/address").asString());
        assertThat(consumer.at("/components/messages/EligibilityChanged/payload/allOf/1/properties/producer/const")
                .asString()).isEqualTo("ms-donors");

        // The schema is not vacuous: the violations the consumer sends to the dead-letter queue fail here too.
        UUID donor = UUID.randomUUID();
        for (String payload : List.of(
                "{\"eligible\":true,\"profileComplete\":true}",
                "{\"donorId\":\"D-1\",\"userId\":null,\"eligible\":true,\"nextEligibleDate\":null,\"profileComplete\":true}",
                "{\"donorId\":\"%s\",\"userId\":\"\",\"eligible\":true,\"nextEligibleDate\":null,\"profileComplete\":true}"
                        .formatted(donor),
                "{\"donorId\":\"%s\",\"userId\":null,\"eligible\":\"yes\",\"nextEligibleDate\":null,\"profileComplete\":true}"
                        .formatted(donor),
                "{\"donorId\":\"%s\",\"userId\":null,\"eligible\":false,\"nextEligibleDate\":\"next week\",\"profileComplete\":true}"
                        .formatted(donor),
                "{\"donorId\":\"%s\",\"userId\":null,\"eligible\":false,\"nextEligibleDate\":null}".formatted(donor))) {
            JsonNode message = envelope(donor, 1, JSON.readTree(payload));
            assertThat(validate(producer, message)).as(payload).isNotEmpty();
            assertThat(validate(consumer, message)).as(payload).isNotEmpty();
        }
    }

    private JsonNode envelope(UUID donor, long version, JsonNode payload) {
        Envelope envelope = new Envelope(UUID.randomUUID(), "donors.eligibility.changed", donor.toString(), version,
                Instant.parse("2026-12-11T10:00:00Z"), 1, "corr-1", null, null, "ms-donors", payload);
        return JSON.readTree(new EnvelopeCodec(JSON).write(envelope));
    }

    private static List<Error> validate(JsonNode asyncApi, JsonNode message) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        ObjectNode root = ((ObjectNode) asyncApi.at("/components/messages/EligibilityChanged/payload")).deepCopy();
        root.set("components", asyncApi.get("components"));
        return registry.getSchema(root).validate(message);
    }

    /** The snapshots of that donor: the queue also receives those of other tests still pending in the outbox. */
    private List<JsonNode> eventsOf(String queue, UUID donor, int expected) {
        List<JsonNode> found = new ArrayList<>();
        Message message;
        while (found.size() < expected && (message = rabbit.receive(queue, 15_000)) != null) {
            JsonNode body = JSON.readTree(message.getBody());
            if (donor.toString().equals(body.at("/payload/donorId").asString())) {
                found.add(body);
            }
        }
        if (found.size() < expected) {
            fail("Only %d of %d snapshots of donor %s reached the queue", found.size(), expected, donor);
        }
        return found;
    }

    private static Set<String> fieldNames(JsonNode object) {
        return new TreeSet<>(object.propertyNames());
    }

    private static List<String> texts(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }
}
