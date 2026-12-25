package ec.yawar.analytics.domain.event;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * What the history keeps of an event: its envelope and, of its payload, only the members allowed for its type.
 *
 * @param aggregateId empty when the aggregate is a donor: the id of a person is never stored here
 * @param known       false when the type is in no list; the payload is then empty
 */
public record StoredEvent(
        UUID eventId,
        String eventType,
        String producer,
        String aggregateId,
        long aggregateVersion,
        Instant occurredAt,
        int schemaVersion,
        String correlationId,
        boolean known,
        Map<String, Object> payload) {
}
