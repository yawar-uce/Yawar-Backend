package ec.yawar.analytics.domain.publication;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A message the service has to publish. Its id is computed from what it says (its type, what it is about and the
 * version of that), so saying the same thing twice is the same message, and whoever receives it twice drops one.
 *
 * @param aggregateId   what it is about
 * @param correlationId the training run that caused it
 * @param payload       the members of its payload, in order; a member may be null
 */
public record Publication(UUID eventId, String eventType, String aggregateId, int aggregateVersion, Instant occurredAt,
        String correlationId, Map<String, Object> payload) {

    public Publication {
        payload = Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }

    public static Publication of(String eventType, String aggregateId, int aggregateVersion, Instant occurredAt,
            UUID runId, Map<String, Object> payload) {
        return new Publication(idOf(eventType, aggregateId, aggregateVersion), eventType, aggregateId,
                aggregateVersion, occurredAt, runId.toString(), payload);
    }

    /** The same for the same type, aggregate and version, here and in any other replica, now and after a restart. */
    public static UUID idOf(String eventType, String aggregateId, int aggregateVersion) {
        return UUID.nameUUIDFromBytes(("ms-analytics:" + eventType + ":" + aggregateId + ":" + aggregateVersion)
                .getBytes(StandardCharsets.UTF_8));
    }
}
