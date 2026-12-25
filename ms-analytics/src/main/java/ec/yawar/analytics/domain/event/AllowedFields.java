package ec.yawar.analytics.domain.event;

import java.util.Map;
import java.util.Set;

/** For each event type, the members of its payload that may be stored. Anything else is dropped. */
public final class AllowedFields {

    private AllowedFields() {
    }

    public static AllowedFields ofTheNetwork() {
        return new AllowedFields();
    }

    /** The event types that have a list. */
    public Set<String> eventTypes() {
        return Set.of();
    }

    /** The names allowed for that type: the member, and for an object or a list of objects the members inside it. */
    public Map<String, Set<String>> of(String eventType) {
        return Map.of();
    }

    /** What may be stored of that event. */
    public StoredEvent keep(IncomingEvent event) {
        return new StoredEvent(event.eventId(), event.eventType(), event.producer(), "not yet", event.aggregateVersion(),
                event.occurredAt(), event.schemaVersion(), event.correlationId(), false, Map.of());
    }
}
