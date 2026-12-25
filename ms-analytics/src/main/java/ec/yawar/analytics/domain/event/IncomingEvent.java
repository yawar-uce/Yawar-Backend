package ec.yawar.analytics.domain.event;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * An event of another service as it arrived: the members of the Yawar envelope that the history keeps, and its whole
 * payload as plain maps, lists and scalars. It lives for one batch and is never stored like this: see
 * {@link AllowedFields}.
 */
public record IncomingEvent(
        UUID eventId,
        String eventType,
        String producer,
        String aggregateId,
        long aggregateVersion,
        Instant occurredAt,
        int schemaVersion,
        String correlationId,
        Map<String, Object> payload) {

    /** Whether the history can hold an event of that instant. */
    public boolean storable() {
        return true;
    }
}
