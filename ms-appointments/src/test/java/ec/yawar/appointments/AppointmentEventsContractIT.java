package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.appointments.domain.CancelReason;
import java.util.ArrayList;
import java.util.Arrays;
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
 * V-02: the messages the outbox relay really publishes to RabbitMQ (full Yawar envelope, as consumers receive them)
 * validate against the messages of docs/asyncapi/ms-appointments.yaml, and carry no personal data.
 */
class AppointmentEventsContractIT extends AbstractBookingAcceptanceIT {

    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;

    @Test
    void contract_bookedAndCancelledMessages_matchAsyncApi() throws Exception {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        JsonNode booked = asyncApi.at("/channels/appointmentBooked");
        JsonNode cancelled = asyncApi.at("/channels/appointmentCancelled");

        // The relay drops events nobody is bound to, so bind a queue to both routing keys before anything happens.
        String exchange = booked.at("/bindings/amqp/exchange/name").asString();
        TopicExchange topic = new TopicExchange(exchange, true, false);
        admin.declareExchange(topic);
        Queue queue = new Queue("contract-it." + UUID.randomUUID(), false, false, false);
        admin.declareQueue(queue);
        for (JsonNode channel : List.of(booked, cancelled)) {
            admin.declareBinding(BindingBuilder.bind(queue).to(topic).with(channel.get("address").asString()));
        }

        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID first = slotId(point, TODAY.plusDays(2), "14:00");
        UUID second = slotId(point, TODAY.plusDays(3), "15:00");
        String user = eligibleDonor();
        var reply = reply(book(user, first, key()).andExpect(status().isCreated()));
        UUID appointment = UUID.fromString(reply.appointmentId());
        reschedule(user, appointment, second, reply.etag()).andExpect(status().isOk());
        cancel(user, appointment).andExpect(status().isNoContent());

        List<JsonNode> messages = eventsOf(queue.getName(), appointment, 4);
        admin.deleteQueue(queue.getName());

        // Arrival order is not guaranteed (at-least-once, no ordering): assert the set of messages.
        assertThat(messages).extracting(m -> m.get("eventType").asString()).containsExactlyInAnyOrder(
                "appointments.appointment.booked", "appointments.appointment.cancelled",
                "appointments.appointment.booked", "appointments.appointment.cancelled");
        assertThat(messages).extracting(m -> m.at("/payload/reason").asString())
                .containsExactlyInAnyOrder("", "RESCHEDULED", "", "DONOR");

        // The enum of the contract equals the code's.
        assertThat(asyncApi.at("/components/schemas/CancelReason/enum").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(CancelReason.values()).map(Enum::name).toList());

        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        for (JsonNode message : messages) {
            String name = message.get("eventType").asString().endsWith("booked") ? "AppointmentBooked"
                    : "AppointmentCancelled";
            List<Error> errors = registry.getSchema(messageSchema(asyncApi, name)).validate(message);
            assertThat(errors).as("message %s", message).isEmpty();
            assertThat(message.get("producer").asString()).isEqualTo("ms-appointments");
            assertThat(message.get("aggregateId").asString()).isEqualTo(appointment.toString());
            // No personal data: the Keycloak subject of the caller and any contact datum stay out.
            assertThat(message.toString()).doesNotContain(user).doesNotContain("@");
            // The time and the public place travel in the booking (YAW-396) and in no other event.
            boolean booking = name.equals("AppointmentBooked");
            assertThat(message.at("/payload/pointName").asString()).isEqualTo(booking ? "Cruz Roja Quito" : "");
            assertThat(message.get("payload").has("startsAt")).isEqualTo(booking);
            assertThat(message.get("payload").has("pointAddress")).isEqualTo(booking);
            assertThat(message.toString().contains("Cruz Roja")).isEqualTo(booking);
            assertThat(message.get("schemaVersion").asInt()).isEqualTo(1);
        }

        // Every message is identified by type + reason + slot, never by its position.
        JsonNode firstBooking = one(messages, "booked", null, first);
        JsonNode freed = one(messages, "cancelled", "RESCHEDULED", first);
        JsonNode taken = one(messages, "booked", null, second);
        JsonNode finalCancel = one(messages, "cancelled", "DONOR", second);
        assertThat(messages).containsExactlyInAnyOrder(firstBooking, freed, taken, finalCancel);
        // The pair shares the one version bump of the move and is told apart by reason and slot.
        assertThat(freed.get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(taken.get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(firstBooking.get("aggregateVersion").asLong()).isZero();
    }

    private static JsonNode one(List<JsonNode> messages, String fact, String reason, UUID slot) {
        List<JsonNode> found = messages.stream()
                .filter(m -> m.get("eventType").asString().equals("appointments.appointment." + fact)
                        && m.at("/payload/slotId").asString().equals(slot.toString())
                        && (reason == null || reason.equals(m.at("/payload/reason").asString())))
                .toList();
        assertThat(found).as("%s %s of slot %s", fact, reason, slot).hasSize(1);
        return found.get(0);
    }

    /**
     * The events of that appointment, in arrival order, which is not meaningful; the queue also gets those of other
     * tests still pending.
     */
    private List<JsonNode> eventsOf(String queue, UUID appointment, int expected) {
        List<JsonNode> found = new ArrayList<>();
        Message message;
        while (found.size() < expected && (message = rabbit.receive(queue, 20_000)) != null) {
            JsonNode body = JSON.readTree(message.getBody());
            if (appointment.toString().equals(body.at("/payload/appointmentId").asString())) {
                found.add(body);
            }
        }
        if (found.size() != expected) {
            fail("Expected %d events of appointment %s, got %d", expected, appointment, found.size());
        }
        return found;
    }

    /** Schema document: the message payload (envelope + eventType + payload) with {@code components} for local refs. */
    private static JsonNode messageSchema(JsonNode asyncApi, String message) {
        ObjectNode root = ((ObjectNode) asyncApi.at("/components/messages/" + message + "/payload")).deepCopy();
        root.set("components", asyncApi.get("components"));
        return root;
    }
}
