package ec.yawar.inventory.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** A message that does not fit its contract goes to the dead-letter queue at once, and its content is never echoed. */
class PayloadsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Envelope envelope(JsonNode payload, int schemaVersion) {
        return new Envelope(UUID.randomUUID(), "inventory.reserve", UUID.randomUUID().toString(), 0, Instant.now(),
                schemaVersion, "corr", null, null, "ms-distribution", payload);
    }

    private static ObjectNode object() {
        return JSON.createObjectNode();
    }

    @Test
    void wellFormedFieldsAreRead() {
        UUID id = UUID.randomUUID();
        ObjectNode payload = object();
        payload.put("reservationId", id.toString());
        payload.put("quantity", 3);
        payload.put("bloodType", "AB_NEG");
        payload.put("donatedAt", "2090-03-04T15:00:00Z");
        payload.put("exceededAllowedTime", true);
        payload.put("somethingNew", "ignored");
        Payloads p = Payloads.of(envelope(payload, 1));

        assertThat(p.uuid("reservationId")).isEqualTo(id);
        assertThat(p.integer("quantity")).isEqualTo(3);
        assertThat(p.enumValue("bloodType", BloodType.class)).isEqualTo(BloodType.AB_NEG);
        assertThat(p.instant("donatedAt")).isEqualTo(Instant.parse("2090-03-04T15:00:00Z"));
        assertThat(p.optionalBoolean("exceededAllowedTime")).isTrue();
        assertThat(p.optionalUuid("bankId")).isNull();
        assertThat(p.optionalBoolean("absent")).isFalse();
    }

    @Test
    void anUnsupportedSchemaVersionOrAPayloadThatIsNotAnObjectIsRefused() {
        assertThatThrownBy(() -> Payloads.of(envelope(object(), 2))).isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> Payloads.of(envelope(JSON.createArrayNode(), 1)))
                .isInstanceOf(NonRetryableMessageException.class);
    }

    @Test
    void missingOrMalformedFieldsAreRefusedWithoutEchoingTheirContent() {
        ObjectNode payload = object();
        payload.put("reservationId", "not-a-uuid-SECRET");
        payload.put("quantity", "three");
        payload.put("bloodType", "Z_POS");
        payload.put("donatedAt", "yesterday");
        payload.put("exceededAllowedTime", "yes");
        Payloads p = Payloads.of(envelope(payload, 1));

        assertThatThrownBy(() -> p.uuid("reservationId")).isInstanceOf(NonRetryableMessageException.class)
                .hasMessageNotContaining("SECRET");
        assertThatThrownBy(() -> p.uuid("requestId")).isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> p.integer("quantity")).isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> p.enumValue("bloodType", BloodType.class))
                .isInstanceOf(NonRetryableMessageException.class).hasMessageNotContaining("Z_POS");
        assertThatThrownBy(() -> p.instant("donatedAt")).isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> p.optionalBoolean("exceededAllowedTime"))
                .isInstanceOf(NonRetryableMessageException.class);
    }
}
