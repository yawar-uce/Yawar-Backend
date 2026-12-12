package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.donors.infrastructure.messaging.DonationRecordedMessage;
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
 * V-02 for the consumed message: the DonationRecorded defined by its producer in docs/asyncapi/ms-appointments.yaml and
 * the parser of ms-donors give the same verdict on what is valid, and the queue is bound to the routing key of the
 * channel. Every sample is an envelope as ms-appointments would put it on the wire.
 */
class DonationRecordedContractIT extends AbstractDonorsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final EnvelopeCodec CODEC = new EnvelopeCodec(JSON);
    private static final Path PRODUCER_CONTRACT = ContractFiles.DOCS.resolve("asyncapi/ms-appointments.yaml");
    private static final String APPOINTMENT = "6d1f5d0e-88a1-4c8e-a3a4-2f0d9b1a7c11";
    private static final String DONOR = "0b9f3c2e-6f1d-4a43-9c1a-5a6a7d6f9b10";

    @Autowired Declarables donorsEventsQueues;

    private record Sample(String name, String payload, boolean valid) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static String payload(String donationId, String donorId, String pointId, String donatedAt, String date) {
        return "{" + String.join(",", List.of(donationId, "\"appointmentId\":\"" + APPOINTMENT + "\"", donorId, pointId,
                donatedAt, date)) + "}";
    }

    private static final String DONATION = "\"donationId\":\"3f1e8a56-12a4-4f1c-9a5e-1d6a1f0c2b77\"";
    private static final String DONOR_ID = "\"donorId\":\"" + DONOR + "\"";
    private static final String POINT = "\"pointId\":\"9a2c7d41-5b3e-4c8f-8d10-6e7f8a9b0c12\"";
    private static final String AT = "\"donatedAt\":\"2026-12-11T20:15:30.123Z\"";
    private static final String DATE = "\"date\":\"2026-12-11\"";

    static Stream<Sample> samples() {
        return Stream.of(
                new Sample("complete", payload(DONATION, DONOR_ID, POINT, AT, DATE), true),
                new Sample("no donationId", payload("\"x\":1", DONOR_ID, POINT, AT, DATE), false),
                new Sample("donationId not a uuid", payload("\"donationId\":\"D-1\"", DONOR_ID, POINT, AT, DATE), false),
                new Sample("no donorId", payload(DONATION, "\"x\":1", POINT, AT, DATE), false),
                new Sample("donorId not a string", payload(DONATION, "\"donorId\":7", POINT, AT, DATE), false),
                new Sample("no pointId", payload(DONATION, DONOR_ID, "\"x\":1", AT, DATE), false),
                new Sample("donatedAt not an instant", payload(DONATION, DONOR_ID, POINT, "\"donatedAt\":\"yesterday\"",
                        DATE), false),
                new Sample("no donatedAt", payload(DONATION, DONOR_ID, POINT, "\"x\":1", DATE), false),
                new Sample("date not a date", payload(DONATION, DONOR_ID, POINT, AT, "\"date\":\"11/12/2026\""), false),
                new Sample("no date", payload(DONATION, DONOR_ID, POINT, AT, "\"x\":1"), false));
    }

    private static Envelope envelope(String eventType, String aggregateId, int schemaVersion, JsonNode payload) {
        return new Envelope(UUID.randomUUID(), eventType, aggregateId, 4, Instant.parse("2026-12-11T20:15:31Z"),
                schemaVersion, "corr-1", null, null, "ms-appointments", payload);
    }

    private static Envelope envelope(String payload) {
        return envelope("appointments.donation.recorded", APPOINTMENT, 1, JSON.readTree(payload));
    }

    private static List<Error> validate(JsonNode asyncApi, Envelope envelope) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        ObjectNode root = ((ObjectNode) asyncApi.at("/components/messages/DonationRecorded/payload")).deepCopy();
        root.set("components", asyncApi.get("components"));
        return registry.getSchema(root).validate(JSON.readTree(CODEC.write(envelope)));
    }

    @ParameterizedTest
    @MethodSource("samples")
    void contract_donationRecorded_schemaAndConsumerGiveTheSameVerdict(Sample sample) {
        JsonNode asyncApi = ContractFiles.read(PRODUCER_CONTRACT);
        Envelope envelope = envelope(sample.payload());

        List<Error> errors = validate(asyncApi, envelope);
        boolean consumerAccepts;
        try {
            DonationRecordedMessage.from(envelope);
            consumerAccepts = true;
        } catch (NonRetryableMessageException e) {
            consumerAccepts = false;
        }

        assertThat(errors.isEmpty()).as("schema verdict, errors: %s", errors).isEqualTo(sample.valid());
        assertThat(consumerAccepts).as("consumer verdict").isEqualTo(sample.valid());
    }

    @Test
    void contract_donationRecorded_theParserReadsTheFieldsAndRejectsWhatTheSchemaCannotExpress() {
        var message = DonationRecordedMessage.from(envelope(payload(DONATION, DONOR_ID, POINT, AT, DATE)));

        assertThat(message.donorId()).hasToString(DONOR);
        assertThat(message.appointmentId()).hasToString(APPOINTMENT);
        assertThat(message.date()).hasToString("2026-12-11");
        assertThat(message.donatedAt()).isEqualTo(Instant.parse("2026-12-11T20:15:30.123Z"));

        JsonNode valid = JSON.readTree(payload(DONATION, DONOR_ID, POINT, AT, DATE));
        // Additive evolution: a field it does not know is ignored.
        ((ObjectNode) valid).put("someLaterField", "x");
        assertThat(DonationRecordedMessage.from(envelope("appointments.donation.recorded", APPOINTMENT, 1, valid)))
                .isEqualTo(message);
        // Envelope rules: type, schema version, and the aggregate being the appointment.
        for (Envelope bad : List.of(
                envelope("appointments.appointment.booked", APPOINTMENT, 1, valid),
                envelope("appointments.donation.recorded", APPOINTMENT, 2, valid),
                envelope("appointments.donation.recorded", DONOR, 1, valid),
                envelope("appointments.donation.recorded", APPOINTMENT, 1, JSON.readTree("[]")))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> DonationRecordedMessage.from(bad))
                    .isInstanceOf(NonRetryableMessageException.class)
                    // The text never echoes the message: identifiers of a person.
                    .message().doesNotContain(DONOR, APPOINTMENT);
        }
    }

    @Test
    void contract_donationRecorded_isConsumedFromTheQueueBoundToTheRoutingKeyOfTheChannel() {
        JsonNode producer = ContractFiles.read(PRODUCER_CONTRACT);
        JsonNode donors = ContractFiles.read(ContractFiles.ASYNCAPI);
        String routingKey = producer.at("/channels/donationRecorded/address").asString();

        assertThat(routingKey).isEqualTo(DonationRecordedMessage.EVENT_TYPE);
        assertThat(producer.at("/operations/publishDonationRecorded/action").asString()).isEqualTo("send");
        assertThat(producer.at("/components/messages/DonationRecorded/payload/allOf/1/properties/producer/const")
                .asString()).isEqualTo("ms-appointments");
        assertThat(producer.at("/channels/donationRecorded/description").asString()).contains("donors.donations");
        assertThat(donors.at("/info/description").asString()).contains("donors.donations");

        List<Queue> queues = donorsEventsQueues.getDeclarables().stream().filter(Queue.class::isInstance)
                .map(Queue.class::cast).toList();
        assertThat(queues).extracting(Queue::getName)
                .containsExactlyInAnyOrder("donors.donations", "donors.donations.retry", "donors.donations.dlq");
        assertThat(queues).allSatisfy(q -> assertThat(q.getArguments()).containsEntry("x-queue-type", "quorum"));
        assertThat(donorsEventsQueues.getDeclarables().stream().filter(Binding.class::isInstance)
                .map(Binding.class::cast).toList())
                .singleElement().satisfies(b -> {
                    assertThat(b.getDestination()).isEqualTo("donors.donations");
                    assertThat(b.getExchange()).isEqualTo("yawar.events");
                    assertThat(b.getRoutingKey()).isEqualTo(routingKey);
                });
    }
}
