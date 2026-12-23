package ec.yawar.appointments.infrastructure.messaging;

import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The {@code donors.eligibility.changed} event of ms-donors (YAW-43) as this service reads it: the contract is the
 * {@code EligibilityChanged} message of docs/asyncapi/ms-appointments.yaml. The aggregate version is the envelope's
 * {@code aggregateVersion} (the version of the donor), which orders the events of one donor.
 *
 * <p>A message that does not fit the contract can never succeed, so every violation is a
 * {@link NonRetryableMessageException}: the platform sends it to the dead-letter queue at once, without retries and
 * without blocking the queue. The exception texts never echo the content of the message (it may hold identifiers of
 * a person). Unknown payload fields are ignored (additive evolution).
 *
 * @param userId the Keycloak subject; null when the donor was anonymized and has none any more
 */
public record EligibilityChangedMessage(UUID donorId, String userId, boolean eligible, LocalDate nextEligibleDate,
        boolean profileComplete, long aggregateVersion) {

    public static final String EVENT_TYPE = "donors.eligibility.changed";
    static final int SCHEMA_VERSION = 1;

    /** @throws NonRetryableMessageException when the envelope does not carry a valid EligibilityChanged */
    public static EligibilityChangedMessage from(Envelope envelope) {
        if (!EVENT_TYPE.equals(envelope.eventType())) {
            throw invalid("unexpected event type");
        }
        if (envelope.schemaVersion() != SCHEMA_VERSION) {
            throw invalid("unsupported schema version");
        }
        JsonNode payload = envelope.payload();
        if (!payload.isObject()) {
            throw invalid("payload is not an object");
        }
        UUID donorId = uuid(payload.get("donorId"), "donorId");
        if (!donorId.equals(aggregateId(envelope))) {
            throw invalid("aggregateId is not the donorId");
        }
        if (envelope.aggregateVersion() < 0) {
            throw invalid("aggregateVersion is negative");
        }
        return new EligibilityChangedMessage(donorId, optionalText(payload.get("userId"), "userId"),
                bool(payload.get("eligible"), "eligible"), optionalDate(payload.get("nextEligibleDate")),
                bool(payload.get("profileComplete"), "profileComplete"), envelope.aggregateVersion());
    }

    /** The projection row this event describes. */
    public Eligibility toEligibility() {
        return new Eligibility(new DonorId(donorId), userId, eligible, nextEligibleDate, profileComplete,
                aggregateVersion);
    }

    private static UUID aggregateId(Envelope envelope) {
        try {
            return UUID.fromString(envelope.aggregateId());
        } catch (IllegalArgumentException e) {
            throw invalid("aggregateId is not a UUID");
        }
    }

    private static UUID uuid(JsonNode node, String field) {
        if (node == null || !node.isString()) {
            throw invalid(field + " is missing or not a string");
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw invalid(field + " is not a UUID");
        }
    }

    private static boolean bool(JsonNode node, String field) {
        if (node == null || !node.isBoolean()) {
            throw invalid(field + " is missing or not a boolean");
        }
        return node.asBoolean();
    }

    private static String optionalText(JsonNode node, String field) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString() || node.asString().isBlank()) {
            throw invalid(field + " is not a non-blank string");
        }
        return node.asString();
    }

    private static LocalDate optionalDate(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw invalid("nextEligibleDate is not a string");
        }
        try {
            return LocalDate.parse(node.asString());
        } catch (DateTimeParseException e) {
            throw invalid("nextEligibleDate is not an ISO date");
        }
    }

    private static NonRetryableMessageException invalid(String reason) {
        return new NonRetryableMessageException("invalid donors.eligibility.changed: " + reason);
    }
}
