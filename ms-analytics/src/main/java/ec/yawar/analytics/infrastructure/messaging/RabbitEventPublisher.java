package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.publication.EventPublisher;
import ec.yawar.analytics.domain.publication.Publication;

/** The events of the service, to the exchange {@code yawar.events}. */
public class RabbitEventPublisher implements EventPublisher {

    @Override
    public void publish(Publication publication) {
        // Nothing yet.
    }
}
