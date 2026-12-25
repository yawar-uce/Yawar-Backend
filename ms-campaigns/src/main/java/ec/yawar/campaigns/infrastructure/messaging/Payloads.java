package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Reads the members of a payload as its contract types them. A message that does not fit can never succeed, so every
 * violation is a {@link NonRetryableMessageException} and the platform sends it to the dead-letter queue at once. The
 * texts name the member and never its content.
 */
final class Payloads {

    private final String message;
    private final JsonNode payload;

    Payloads(String message, JsonNode payload) {
        this.message = message;
        if (payload == null || !payload.isObject()) {
            throw invalid("payload is not an object");
        }
        this.payload = payload;
    }

    boolean has(String member) {
        return payload.has(member);
    }

    UUID uuid(String member) {
        JsonNode node = payload.get(member);
        if (node == null || !node.isString()) {
            throw invalid(member + " is missing or not a string");
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw invalid(member + " is not a UUID");
        }
    }

    BloodType bloodType(String member) {
        JsonNode node = payload.get(member);
        if (node != null && node.isString()) {
            for (BloodType type : BloodType.values()) {
                if (type.name().equals(node.asString())) {
                    return type;
                }
            }
        }
        throw invalid(member + " is missing or not a blood type of the contract");
    }

    LocalDate date(String member) {
        JsonNode node = payload.get(member);
        if (node == null || !node.isString()) {
            throw invalid(member + " is missing or not a string");
        }
        try {
            return LocalDate.parse(node.asString());
        } catch (DateTimeParseException e) {
            throw invalid(member + " is not a date");
        }
    }

    boolean bool(String member) {
        JsonNode node = payload.get(member);
        if (node == null || !node.isBoolean()) {
            throw invalid(member + " is missing or not a boolean");
        }
        return node.asBoolean();
    }

    int notNegative(String member) {
        JsonNode node = payload.get(member);
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt() || node.asInt() < 0) {
            throw invalid(member + " is missing or not a number from 0");
        }
        return node.asInt();
    }

    int positive(String member) {
        int value = notNegative(member);
        if (value < 1) {
            throw invalid(member + " is not a number from 1");
        }
        return value;
    }

    /** An array of UUIDs with at most {@code most} elements. */
    List<UUID> uuids(String member, int most) {
        JsonNode node = payload.get(member);
        if (node == null || !node.isArray() || node.size() > most) {
            throw invalid(member + " is missing, not an array or longer than " + most);
        }
        List<UUID> ids = new ArrayList<>(node.size());
        for (JsonNode element : node) {
            if (!element.isString()) {
                throw invalid(member + " has an element that is not a string");
            }
            try {
                ids.add(UUID.fromString(element.asString()));
            } catch (IllegalArgumentException e) {
                throw invalid(member + " has an element that is not a UUID");
            }
        }
        return ids;
    }

    String text(String member) {
        JsonNode node = payload.get(member);
        if (node == null || !node.isString()) {
            throw invalid(member + " is missing or not a string");
        }
        return node.asString();
    }

    /** A command says exactly what its contract lists: a member nobody knows could change what is asked. */
    void onlyMembers(java.util.Set<String> allowed) {
        if (!allowed.containsAll(payload.propertyNames())) {
            throw invalid("payload has a member that is not in the contract");
        }
    }

    NonRetryableMessageException invalid(String reason) {
        return new NonRetryableMessageException("invalid " + message + ": " + reason);
    }
}
