package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.ingest.EventSink;
import ec.yawar.analytics.application.ingest.EventSource;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

/** The events of the network from the queue {@code analytics.events} of RabbitMQ. */
public class RabbitEventSource implements EventSource {

    public static final String QUEUE = "analytics.events";

    RabbitEventSource(ConnectionFactory connectionFactory, IngestionProperties properties, BatchHandler handler) {
    }

    @Override
    public void deliverTo(EventSink sink) {
        // Nothing yet.
    }

    @Override
    public void stop() {
        // Nothing yet.
    }
}
