package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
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

    /** The objects of an array that must have at least one. */
    List<Payloads> objects(String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw invalid(field + " is missing or empty");
        }
        List<Payloads> objects = new ArrayList<>(node.size());
        for (JsonNode element : node) {
            if (!element.isObject()) {
                throw invalid(field + " holds something that is not an object");
            }
            objects.add(new Payloads(messageType, element));
        }
        return objects;
    }

    String text(String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isString()) {
            throw invalid(field + " is missing or not a string");
        }
        return node.asString();
    }

    <E extends Enum<E>> E enumValue(String field, Class<E> type) {
        String value = text(field);
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            throw invalid(field + " is not a known value");
        }
    }

    NonRetryableMessageException invalid(String reason) {
        return new NonRetryableMessageException("invalid " + messageType + ": " + reason);
    }
}
