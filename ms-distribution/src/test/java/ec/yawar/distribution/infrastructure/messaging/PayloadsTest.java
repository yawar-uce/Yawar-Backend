package ec.yawar.distribution.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.distribution.domain.BloodType;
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
        return new Envelope(UUID.randomUUID(), "inventory.units.reserved", UUID.randomUUID().toString(), 0, Instant.now(),
                schemaVersion, "corr", null, null, "ms-inventory", payload);
    }

    private static ObjectNode object() {
        return JSON.createObjectNode();
    }

    @Test
    void wellFormedFieldsAreRead() {
        UUID id = UUID.randomUUID();
        ObjectNode payload = object();
        payload.put("reservationId", id.toString());
        payload.put("bloodType", "AB_NEG");
        payload.put("donatedAt", "2090-03-04T15:00:00Z");
        payload.put("somethingNew", "ignored");
        Payloads p = Payloads.of(envelope(payload, 1));

        assertThat(p.uuid("reservationId")).isEqualTo(id);
        assertThat(p.enumValue("bloodType", BloodType.class)).isEqualTo(BloodType.AB_NEG);
        assertThat(p.instant("donatedAt")).isEqualTo(Instant.parse("2090-03-04T15:00:00Z"));
        assertThat(p.optionalUuid("bankId")).isNull();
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
        payload.put("bloodType", "Z_POS");
        payload.put("donatedAt", "yesterday");
        Payloads p = Payloads.of(envelope(payload, 1));

        assertThatThrownBy(() -> p.uuid("reservationId")).isInstanceOf(NonRetryableMessageException.class)
                .hasMessageNotContaining("SECRET");
        assertThatThrownBy(() -> p.uuid("requestId")).isInstanceOf(NonRetryableMessageException.class);
        assertThatThrownBy(() -> p.enumValue("bloodType", BloodType.class))
                .isInstanceOf(NonRetryableMessageException.class).hasMessageNotContaining("Z_POS");
        assertThatThrownBy(() -> p.instant("donatedAt")).isInstanceOf(NonRetryableMessageException.class);
    }

    @Test
    void aListMustHaveAtLeastOneElementAndOnlyObjects() {
        ObjectNode payload = object();
        payload.putArray("units").addObject().put("bloodType", "O_NEG");
        payload.putArray("empty");
        payload.putArray("mixed").add("text");
        Payloads p = Payloads.of(envelope(payload, 1));

        assertThat(p.objects("units")).singleElement()
                .satisfies(unit -> assertThat(unit.enumValue("bloodType", BloodType.class)).isEqualTo(BloodType.O_NEG));
        for (String field : new String[] {"empty", "mixed", "absent"}) {
            assertThatThrownBy(() -> p.objects(field)).isInstanceOf(NonRetryableMessageException.class);
        }
    }
}
