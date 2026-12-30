package ec.yawar.analytics.infrastructure.messaging;

import com.rabbitmq.client.Channel;
import ec.yawar.analytics.application.ingest.EventSink;
import ec.yawar.analytics.application.ingest.StoreUnavailableException;
import ec.yawar.analytics.domain.event.IncomingEvent;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.support.SafeErrors;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import tools.jackson.databind.JsonNode;

/**
 * What is done with one batch of messages of the queue of events. The acknowledgement leaves only after the sink
 * returned:
 * <ul>
 *   <li>the sink returned: the whole batch is acknowledged. What is not a Yawar envelope and what the sink gave back
 *       was first put aside in the dead letters, each message alone;</li>
 *   <li>the store is not available, or a message could not be put aside: nothing is acknowledged, the whole batch goes
 *       back to the queue and the reader waits {@code retryDelay} before it reads again. No attempt is counted: a
 *       database that is down for an hour sends nothing to the dead letters.</li>
 * </ul>
 * A process that dies between the store and the acknowledgement gets the batch again; the history counts it once.
 */
class BatchHandler {

    private static final Logger log = LoggerFactory.getLogger(BatchHandler.class);

    private final EnvelopeCodec codec;
    private final IngestionProperties properties;
    private final DeadLetters deadLetters;
    private final Pause pause;

    BatchHandler(EnvelopeCodec codec, IngestionProperties properties, DeadLetters deadLetters, Pause pause) {
        this.codec = codec;
        this.properties = properties;
        this.deadLetters = deadLetters;
        this.pause = pause;
    }

    void handle(EventSink sink, List<Message> messages, Channel channel) {
        if (messages.isEmpty()) {
            return;
        }
        long last = messages.get(messages.size() - 1).getMessageProperties().getDeliveryTag();
        Map<Message, String> aside = new LinkedHashMap<>();
        List<IncomingEvent> events = new ArrayList<>();
        Map<IncomingEvent, Message> origin = new IdentityHashMap<>();
        for (Message message : messages) {
            try {
                IncomingEvent event = event(message);
                events.add(event);
                origin.put(event, message);
            } catch (RuntimeException notAnEvent) {
                aside.put(message, "not a Yawar envelope: " + SafeErrors.describe(notAnEvent));
            }
        }
        try {
            try {
                for (IncomingEvent never : accepted(sink, events)) {
                    aside.put(origin.get(never), "the history cannot hold this event");
                }
            } catch (StoreUnavailableException notNow) {
                log.warn("The history is not available; {} message(s) go back to the queue and wait: {}",
                        messages.size(), SafeErrors.describe(notNow));
                again(channel, last);
                return;
            }
            for (Map.Entry<Message, String> one : aside.entrySet()) {
                if (!deadLetters.putAside(one.getKey(), one.getValue())) {
                    again(channel, last);
                    return;
                }
            }
            channel.basicAck(last, true);
        } catch (IOException e) {
            throw new UncheckedIOException("The channel of the events failed; the batch will be read again", e);
        }
    }

    /**
     * What the sink cannot store. A failure nobody expected is not allowed to stop the queue: the events are then
     * given one by one, and the one that fails alone is put aside.
     */
    private List<IncomingEvent> accepted(EventSink sink, List<IncomingEvent> events) {
        if (events.isEmpty()) {
            return List.of();
        }
        try {
            return sink.accept(events);
        } catch (StoreUnavailableException notNow) {
            throw notNow;
        } catch (RuntimeException unexpected) {
            if (events.size() == 1) {
                log.error("Event {} of type {} cannot be handled and is put aside: {}", events.get(0).eventId(),
                        events.get(0).eventType(), SafeErrors.describe(unexpected));
                return events;
            }
            List<IncomingEvent> never = new ArrayList<>();
            for (IncomingEvent event : events) {
                never.addAll(accepted(sink, List.of(event)));
            }
            return never;
        }
    }

    private IncomingEvent event(Message message) {
        Envelope envelope = codec.read(message.getBody());
        return new IncomingEvent(envelope.eventId(), envelope.eventType(), envelope.producer(), envelope.aggregateId(),
                envelope.aggregateVersion(), envelope.occurredAt(), envelope.schemaVersion(), envelope.correlationId(),
                members(envelope.payload()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> members(JsonNode payload) {
        return payload.isObject() ? codec.mapper().treeToValue(payload, Map.class) : Map.of();
    }

    /** Nothing of the batch is acknowledged: it goes back to the queue, and the reader waits before it reads again. */
    private void again(Channel channel, long last) throws IOException {
        channel.basicNack(last, true, true);
        try {
            pause.of(properties.retryDelay());
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        }
    }
}
