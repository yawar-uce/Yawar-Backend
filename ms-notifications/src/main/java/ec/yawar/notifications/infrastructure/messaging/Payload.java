package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Reads the payload of an event. What is missing or has another type can never succeed, so it goes to the dead-letter
 * queue at once; the text of the error names the member and never its value. Unknown members are ignored.
 */
record Payload(String eventType, JsonNode body) {

    static Payload of(Envelope envelope) {
        return new Payload(envelope.eventType(), envelope.payload());
    }

    UUID id(String name) {
        try {
            return UUID.fromString(text(name));
        } catch (IllegalArgumentException e) {
            throw invalid(name);
        }
    }

    String text(String name) {
        String value = optionalText(name);
        if (value == null) {
            throw invalid(name);
        }
        return value;
    }

    /** Null when it is absent or null. */
    String optionalText(String name) {
        JsonNode node = body.path(name);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (!node.isString() || node.asString().isBlank()) {
            throw invalid(name);
        }
        return node.asString();
    }

    LocalDate date(String name) {
        try {
            return LocalDate.parse(text(name));
        } catch (DateTimeException e) {
            throw invalid(name);
        }
    }

    /** Null when it is absent or null. */
    Instant optionalInstant(String name) {
        String value = optionalText(name);
        try {
            return value == null ? null : Instant.parse(value);
        } catch (DateTimeException e) {
            throw invalid(name);
        }
    }

    int number(String name) {
        if (!body.path(name).isInt()) {
            throw invalid(name);
        }
        return body.path(name).asInt();
    }

    boolean flag(String name) {
        if (!body.path(name).isBoolean()) {
            throw invalid(name);
        }
        return body.path(name).asBoolean();
    }

    NonRetryableMessageException invalid(String name) {
        return new NonRetryableMessageException("invalid " + eventType + ": " + name);
    }
}
