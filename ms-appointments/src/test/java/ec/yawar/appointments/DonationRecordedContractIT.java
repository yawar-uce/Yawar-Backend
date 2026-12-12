package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * V-02: the DonationRecorded message the outbox relay really publishes to RabbitMQ (full Yawar envelope, as consumers
 * receive it) validates against docs/asyncapi/ms-appointments.yaml and carries exactly the six documented fields.
 */
class DonationRecordedContractIT extends AbstractBookingAcceptanceIT {

    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;

    @Test
    void contract_donationRecordedMessage_matchesAsyncApi() throws Exception {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        JsonNode channel = asyncApi.at("/channels/donationRecorded");
        assertThat(channel.get("address").asString()).isEqualTo(RECORDED);

        // The relay drops events nobody is bound to, so bind a queue before anything happens.
        TopicExchange topic = new TopicExchange(channel.at("/bindings/amqp/exchange/name").asString(), true, false);
        admin.declareExchange(topic);
        Queue queue = new Queue("contract-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(topic).with(channel.get("address").asString()));

        Created point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        UUID appointment = appointmentToday(point.id(), donor);
        String staffSubject = "staff-" + UUID.randomUUID();
        intake(appointment, key(), staff(staffSubject)).andExpect(status().isCreated());

        // Other tests may leave events in flight: pick ours by appointment id, never by position.
        JsonNode message = null;
        Message received;
        while (message == null && (received = rabbit.receive(queue.getName(), 20_000)) != null) {
            JsonNode body = JSON.readTree(received.getBody());
            if (appointment.toString().equals(body.at("/payload/appointmentId").asString())) {
                message = body;
            }
        }
        admin.deleteQueue(queue.getName());
        if (message == null) {
            fail("No DonationRecorded message for appointment %s", appointment);
        }

        ObjectNode schema = ((ObjectNode) asyncApi.at("/components/messages/DonationRecorded/payload")).deepCopy();
        schema.set("components", asyncApi.get("components"));
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        List<Error> errors = registry.getSchema(schema).validate(message);
        assertThat(errors).as("message %s", message).isEmpty();

        assertThat(message.get("eventType").asString()).isEqualTo(RECORDED);
        assertThat(message.get("producer").asString()).isEqualTo("ms-appointments");
        assertThat(message.get("aggregateId").asString()).isEqualTo(appointment.toString());
        assertThat(message.get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(message.get("payload").propertyNames()).containsExactlyInAnyOrder("donationId", "appointmentId",
                "donorId", "pointId", "donatedAt", "date");
        // Identifiers only: neither subject (staff, donor) nor any name travels.
        assertThat(message.toString()).doesNotContain(staffSubject).doesNotContain(donor).doesNotContain("Cruz Roja");
    }
}
