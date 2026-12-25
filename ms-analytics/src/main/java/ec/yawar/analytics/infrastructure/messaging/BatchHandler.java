package ec.yawar.analytics.infrastructure.messaging;

import com.rabbitmq.client.Channel;
import ec.yawar.analytics.application.ingest.EventSink;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.util.List;
import org.springframework.amqp.core.Message;

/** What is done with one batch of messages of the queue of events. */
class BatchHandler {

    BatchHandler(EnvelopeCodec codec, IngestionProperties properties, DeadLetters deadLetters, Pause pause) {
    }

    void handle(EventSink sink, List<Message> messages, Channel channel) {
        // Nothing yet.
    }
}
