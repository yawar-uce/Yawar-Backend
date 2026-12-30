package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.donors.application.ResolveAudienceUseCase.Mode;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The command {@code donors.resolve-audience} of ms-campaigns as this service reads it: the contract is the
 * {@code ResolveAudience} message of docs/asyncapi/ms-campaigns.yaml.
 *
 * <p>Parsing is as strict as the contract: a command that does not fit can never succeed, so every violation is a
 * {@link NonRetryableMessageException} and the platform sends it to the dead-letter queue at once. Unlike an event, a
 * command with a member this service does not know is refused too: it could be a condition on the donors, and
 * answering without it would give ms-campaigns an audience it did not ask for. The texts never echo the content of the
 * message: they end in a log and in a header, and the blood type must be in neither.
 */
public record ResolveAudienceMessage(UUID audienceId, Mode mode, BloodType bloodType, UUID pointId) {

    public static final String EVENT_TYPE = "donors.resolve-audience";
    static final int SCHEMA_VERSION = 1;

    private static final Set<String> MEMBERS = Set.of("audienceId", "mode", "bloodType", "pointId");
    /** The names of the contract, which are shorter than the ones of this service. */
    private static final Map<String, BloodType> TYPES = Map.of(
            "O_NEG", BloodType.O_NEGATIVE, "O_POS", BloodType.O_POSITIVE,
            "A_NEG", BloodType.A_NEGATIVE, "A_POS", BloodType.A_POSITIVE,
            "B_NEG", BloodType.B_NEGATIVE, "B_POS", BloodType.B_POSITIVE,
            "AB_NEG", BloodType.AB_NEGATIVE, "AB_POS", BloodType.AB_POSITIVE);

    /** @throws NonRetryableMessageException when the envelope does not carry a valid ResolveAudience */
    public static ResolveAudienceMessage from(Envelope envelope) {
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
        if (!MEMBERS.containsAll(payload.propertyNames())) {
            throw invalid("payload has a member that is not in the contract");
        }
        if (!payload.has("pointId")) {
            throw invalid("pointId is missing");
        }
        JsonNode point = payload.get("pointId");
        return new ResolveAudienceMessage(uuid(payload.get("audienceId"), "audienceId"), mode(payload.get("mode")),
                bloodType(payload.get("bloodType")), point.isNull() ? null : uuid(point, "pointId"));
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

    private static Mode mode(JsonNode node) {
        if (node == null || !node.isString()) {
            throw invalid("mode is missing or not a string");
        }
        return switch (node.asString()) {
            case "COUNT" -> Mode.COUNT;
            case "LAUNCH" -> Mode.LAUNCH;
            default -> throw invalid("mode is not one of the contract");
        };
    }

    private static BloodType bloodType(JsonNode node) {
        BloodType type = node == null || !node.isString() ? null : TYPES.get(node.asString());
        if (type == null) {
            throw invalid("bloodType is missing or not one of the contract");
        }
        return type;
    }

    private static NonRetryableMessageException invalid(String reason) {
        return new NonRetryableMessageException("invalid donors.resolve-audience: " + reason);
    }
}
