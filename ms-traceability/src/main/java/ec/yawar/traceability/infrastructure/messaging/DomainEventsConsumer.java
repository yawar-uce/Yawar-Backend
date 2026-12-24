package ec.yawar.traceability.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.traceability.application.ledger.RecordEvent;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import org.springframework.stereotype.Component;

/** Every event of the exchange, whatever its type, goes to the ledger ({@code docs/asyncapi/ms-traceability.yaml}). */
@Component
class DomainEventsConsumer extends BaseConsumer {

    static final String QUEUE = "traceability.events";

    private final RecordEvent recordEvent;

    DomainEventsConsumer(ConsumerSupport support, RecordEvent recordEvent) {
        super(support);
        this.recordEvent = recordEvent;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        recordEvent.record(new DomainEvent(envelope.eventId(), envelope.eventType(), envelope.aggregateId(),
                envelope.aggregateVersion(), envelope.occurredAt(), envelope.producer(), envelope.correlationId(),
                CanonicalJson.withoutUserId(envelope.payload())));
    }
}
