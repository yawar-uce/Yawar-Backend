package ec.yawar.platform.mongo;

import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.platform.inbox.ConsumerTopology;
import ec.yawar.platform.support.PublisherConfirms;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.UUID;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** One RabbitMQ for the integration tests of the module, started once and stopped with the JVM. */
final class RabbitFixture {

    private static final RabbitMQContainer CONTAINER = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");
    private static RabbitFixture shared;

    private final CachingConnectionFactory connectionFactory;
    private final RabbitAdmin admin;
    private final RabbitTemplate reader;

    private RabbitFixture() {
        CONTAINER.start();
        connectionFactory = confirming(CONTAINER.getHost(), CONTAINER.getAmqpPort());
        connectionFactory.setUsername(CONTAINER.getAdminUsername());
        connectionFactory.setPassword(CONTAINER.getAdminPassword());
        admin = new RabbitAdmin(connectionFactory);
        admin.declareExchange(ConsumerTopology.events());
        admin.declareExchange(ConsumerTopology.commands());
        reader = new RabbitTemplate(connectionFactory);
    }

    static synchronized RabbitFixture shared() {
        if (shared == null) {
            shared = new RabbitFixture();
        }
        return shared;
    }

    private static CachingConnectionFactory confirming(String host, int port) {
        CachingConnectionFactory factory = new CachingConnectionFactory(host, port);
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        return factory;
    }

    static String amqpUri() {
        shared();
        return CONTAINER.getAmqpUrl();
    }

    /** The template a relay publishes with: mandatory, with confirms and returns. */
    RabbitTemplate publisher() {
        return PublisherConfirms.mandatoryTemplate(connectionFactory);
    }

    /** A template whose broker does not answer: nothing listens on its port. */
    static RabbitTemplate publisherToABrokerThatIsDown() {
        try (ServerSocket free = new ServerSocket(0)) {
            return PublisherConfirms.mandatoryTemplate(confirming("localhost", free.getLocalPort()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Queue bound to {@code yawar.events} with the pattern, to see what a relay sends. Exclusive but not auto-delete:
     * a receive with a timeout cancels its consumer, and an auto-delete queue would disappear with it.
     */
    String captureQueue(String routingKey) {
        Queue queue = new Queue("it.capture." + UUID.randomUUID(), false, true, false);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(new TopicExchange(Exchanges.EVENTS)).with(routingKey));
        return queue.getName();
    }

    RabbitTemplate reader() {
        return reader;
    }
}
