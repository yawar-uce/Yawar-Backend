package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * V-02: the messages the outbox relay really publishes to RabbitMQ (full Yawar envelope, as consumers receive them)
 * validate against the messages of docs/asyncapi/ms-cold-chain.yaml, route by the channel addresses of the contract and
 * carry identifiers, the fridge label and measurements only.
 */
class ExcursionEventsContractIT extends AbstractExcursionIT {

    private static final Map<String, String> MESSAGE_BY_ROUTING_KEY = Map.of(
            "coldchain.excursion.started", "ExcursionStarted",
            "coldchain.excursion.detected", "TemperatureExcursionDetected",
            "coldchain.excursion.closed", "ExcursionClosed");

    @Test
    void contract_startedDetectedAndClosedMessages_matchAsyncApi() {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        JsonNode started = asyncApi.at("/channels/excursionStarted");
        JsonNode detected = asyncApi.at("/channels/excursionDetected");
        JsonNode closed = asyncApi.at("/channels/excursionClosed");
        assertThat(detected.at("/bindings/amqp/exchange/name").asString()).isEqualTo("yawar.events");
        assertThat(MESSAGE_BY_ROUTING_KEY.keySet()).containsExactlyInAnyOrder(started.get("address").asString(),
                detected.get("address").asString(), closed.get("address").asString());
        String queue = bind(started.get("address").asString(), detected.get("address").asString(),
                closed.get("address").asString());
        UUID fridge = fridge();

        process(fridge, 0, 8.0, 40, 8.5);
        process(fridge, 50, 4.0);

        List<JsonNode> messages = messagesOf(queue, fridge, 3, 30_000);
        assertThat(messages).hasSize(3);
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        for (JsonNode message : messages) {
            String name = MESSAGE_BY_ROUTING_KEY.get(message.get("eventType").asString());
            List<Error> errors = registry.getSchema(messageSchema(asyncApi, name)).validate(message);
            assertThat(errors).as("message %s", message).isEmpty();
            assertThat(message.get("producer").asString()).isEqualTo("ms-cold-chain");
            assertThat(message.get("aggregateId").asString()).isEqualTo(message.at("/payload/excursionId").asString());
            // Identifiers, a fridge label and measurements: no name or contact data of any person.
            assertThat(message.toString()).doesNotContain("@");
        }
        JsonNode first = byType(messages, "started");
        JsonNode second = byType(messages, "detected");
        JsonNode third = byType(messages, "closed");
        assertThat(first.get("aggregateVersion").asLong()).isEqualTo(1);
        assertThat(second.get("aggregateVersion").asLong()).isEqualTo(2);
        assertThat(third.get("aggregateVersion").asLong()).isEqualTo(3);
        assertThat(first.at("/payload/excursionId").asString()).isEqualTo(second.at("/payload/excursionId").asString())
                .isEqualTo(third.at("/payload/excursionId").asString());
        assertThat(first.at("/payload/detectedLate").asBoolean()).isFalse();
        assertThat(second.at("/payload/allowedSeconds").asLong()).isEqualTo(30);
        assertThat(third.at("/payload/durationSeconds").asLong()).isEqualTo(50);
        assertThat(third.at("/payload/exceededAllowedTime").asBoolean()).isTrue();
        assertThat(third.at("/payload/maxTemperature").asDouble()).isEqualTo(8.5);
        for (JsonNode message : messages) {
            assertThat(message.at("/payload/demo").isBoolean()).as("demo of %s", message.get("eventType")).isTrue();
            assertThat(message.at("/payload/demo").asBoolean()).as("a real fridge").isFalse();
        }
    }

    /**
     * YAW-296: a fridge registered for a demonstration (the simulator against qa or production) says so in its three
     * events, so whoever acts on them (the quarantine of ms-inventory, the audit trail) can tell it was not real.
     */
    @Test
    void contract_theEventsOfADemonstrationFridge_carryDemoTrue() {
        JsonNode asyncApi = ContractFiles.read(ContractFiles.ASYNCAPI);
        String queue = bind(MESSAGE_BY_ROUTING_KEY.keySet().toArray(String[]::new));
        UUID fridge = fridge();
        jdbc.sql("UPDATE fridge SET demo = true WHERE id = ?").param(fridge).update();

        process(fridge, 0, 8.0, 40, 8.5);
        process(fridge, 50, 4.0);

        List<JsonNode> messages = messagesOf(queue, fridge, 3, 30_000);
        assertThat(messages).hasSize(3);
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        for (JsonNode message : messages) {
            String name = MESSAGE_BY_ROUTING_KEY.get(message.get("eventType").asString());
            assertThat(registry.getSchema(messageSchema(asyncApi, name)).validate(message)).as("message %s", message)
                    .isEmpty();
            assertThat(message.at("/payload/demo").asBoolean()).as("demo of %s", message.get("eventType")).isTrue();
        }
        for (String payload : List.of("ExcursionStarted", "TemperatureExcursionDetected", "ExcursionClosed")) {
            List<String> required = new java.util.ArrayList<>();
            asyncApi.at("/components/schemas/" + payload + "/required").forEach(n -> required.add(n.asString()));
            assertThat(required).as("required of %s", payload).contains("demo");
        }
    }

    private static JsonNode byType(List<JsonNode> messages, String fact) {
        return messages.stream().filter(m -> m.get("eventType").asString().endsWith("." + fact)).findFirst()
                .orElseThrow();
    }

    /** Schema document: the message payload (envelope + eventType + payload) with {@code components} for local refs. */
    private static JsonNode messageSchema(JsonNode asyncApi, String message) {
        ObjectNode root = ((ObjectNode) asyncApi.at("/components/messages/" + message + "/payload")).deepCopy();
        root.set("components", asyncApi.get("components"));
        return root;
    }
}
