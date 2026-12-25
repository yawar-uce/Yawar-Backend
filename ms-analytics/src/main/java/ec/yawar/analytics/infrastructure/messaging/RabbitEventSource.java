package ec.yawar.analytics.infrastructure.messaging;

import com.rabbitmq.client.Channel;
import ec.yawar.analytics.application.ingest.EventSink;
import ec.yawar.analytics.application.ingest.EventSource;
import java.util.List;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareBatchMessageListener;

/**
 * The events of the network from the queue {@code analytics.events} of RabbitMQ, in batches.
 *
 * <p>One consumer, and the broker hands it at most {@code batchSize} messages that are not acknowledged yet (the
 * prefetch): that is all the service ever holds in memory, however long the queue is. A batch goes to the
 * {@link BatchHandler} when it is full or when {@code batchWait} went by without a new message, and never later than
 * {@code batchWait} after its first message. Acknowledgements are manual: the handler sends them.
 */
public class RabbitEventSource implements EventSource {

    public static final String QUEUE = "analytics.events";

    private final ConnectionFactory connectionFactory;
    private final IngestionProperties properties;
    private final BatchHandler handler;
    private SimpleMessageListenerContainer reader;

    RabbitEventSource(ConnectionFactory connectionFactory, IngestionProperties properties, BatchHandler handler) {
        this.connectionFactory = connectionFactory;
        this.properties = properties;
        this.handler = handler;
    }

    @Override
    public synchronized void deliverTo(EventSink sink) {
        if (reader != null) {
            throw new IllegalStateException("The events are already being read");
        }
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setBeanName("analytics-events");
        container.setQueueNames(QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setConcurrentConsumers(1);
        container.setPrefetchCount(properties.batchSize());
        container.setConsumerBatchEnabled(true);
        container.setBatchSize(properties.batchSize());
        container.setReceiveTimeout(properties.batchWait().toMillis());
        container.setBatchReceiveTimeout(properties.batchWait().toMillis());
        container.setMessageListener(new ChannelAwareBatchMessageListener() {
            @Override
            public void onMessageBatch(List<Message> messages, Channel channel) {
                handler.handle(sink, messages, channel);
            }
        });
        container.afterPropertiesSet();
        container.start();
        reader = container;
    }

    @Override
    public synchronized void stop() {
        if (reader != null) {
            reader.stop();
            reader = null;
        }
    }
}
