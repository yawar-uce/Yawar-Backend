package ec.yawar.inventory.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Reads the fields of a message payload. A message that does not fit its contract can never succeed, so every
 * violation is a {@link NonRetryableMessageException}: the platform moves it to the dead-letter queue at once. The
 * exception texts name the field and never echo its content. Unknown fields are ignored (additive evolution).
 */
final class Payloads {

    private final String messageType;
    private final JsonNode payload;

    private Payloads(String messageType, JsonNode payload) {
        this.messageType = messageType;
        this.payload = payload;
    }

    /** @throws NonRetryableMessageException wrong schema version or a payload that is not an object */
    static Payloads of(Envelope envelope) {
        Payloads p = new Payloads(envelope.eventType(), envelope.payload());
        if (envelope.schemaVersion() != 1) {
            throw p.invalid("unsupported schema version");
        }
        if (envelope.payload() == null || !envelope.payload().isObject()) {
            throw p.invalid("payload is not an object");
        }
        return p;
    }

    UUID uuid(String field) {
        UUID value = optionalUuid(field);
        if (value == null) {
            throw invalid(field + " is missing");
        }
        return value;
    }

    UUID optionalUuid(String field) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw invalid(field + " is not a string");
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw invalid(field + " is not a UUID");
        }
    }

    Instant instant(String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isString()) {
            throw invalid(field + " is missing or not a string");
        }
        try {
            return Instant.parse(node.asString());
        } catch (DateTimeParseException e) {
            throw invalid(field + " is not an ISO-8601 instant");
        }
    }

    int integer(String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            throw invalid(field + " is missing or not an integer");
        }
        return node.asInt();
    }

    boolean optionalBoolean(String field) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull()) {
            return false;
        }
        if (!node.isBoolean()) {
            throw invalid(field + " is not a boolean");
        }
        return node.asBoolean();
    }

    <E extends Enum<E>> E enumValue(String field, Class<E> type) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isString()) {
            throw invalid(field + " is missing or not a string");
        }
        try {
            return Enum.valueOf(type, node.asString());
        } catch (IllegalArgumentException e) {
            throw invalid(field + " is not a known value");
        }
    }

    NonRetryableMessageException invalid(String reason) {
        return new NonRetryableMessageException("invalid " + messageType + ": " + reason);
    }
}
