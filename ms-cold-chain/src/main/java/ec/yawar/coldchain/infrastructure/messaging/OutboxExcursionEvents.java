package ec.yawar.coldchain.infrastructure.messaging;

import ec.yawar.coldchain.application.ExcursionEvents;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import org.springframework.stereotype.Component;

/**
 * {@link ExcursionEvents} on the transactional outbox of yawar-platform: the rows are written in the caller's
 * transaction and the relay publishes them to {@code yawar.events} after commit. Nothing goes to RabbitMQ from here.
 *
 * <p>Routing keys {@value #STARTED}, {@value #DETECTED} and {@value #CLOSED}; aggregate {@code excursion} with its id,
 * version 1 for the start, 2 for exceeding the allowed time and 3 for the closing, so a consumer that sees them out of
 * order keeps the highest. Delivery is at-least-once, consumers deduplicate by {@code eventId}.
 */
@Component
class OutboxExcursionEvents implements ExcursionEvents {

    static final String STARTED = "coldchain.excursion.started";
    static final String DETECTED = "coldchain.excursion.detected";
    static final String CLOSED = "coldchain.excursion.closed";
    private static final String AGGREGATE = "excursion";

    private final Outbox outbox;

    OutboxExcursionEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void started(Started event) {
        outbox.append(OutboxMessage.event(STARTED, AGGREGATE, event.excursionId().toString(), 1, event));
    }

    @Override
    public void detected(Detected event) {
        outbox.append(OutboxMessage.event(DETECTED, AGGREGATE, event.excursionId().toString(), 2, event));
    }

    @Override
    public void closed(Closed event) {
        outbox.append(OutboxMessage.event(CLOSED, AGGREGATE, event.excursionId().toString(), 3, event));
    }
}
