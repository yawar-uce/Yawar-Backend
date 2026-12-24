package ec.yawar.traceability.domain.ledger;

import java.time.Instant;
import java.util.UUID;

/**
 * A domain event as the ledger keeps it.
 *
 * @param payload canonical JSON (see {@code docs/asyncapi/ms-traceability.yaml}), already without {@code userId}
 */
public record DomainEvent(UUID eventId, String eventType, String aggregateId, long aggregateVersion,
        Instant occurredAt, String producer, String correlationId, String payload) {
}
