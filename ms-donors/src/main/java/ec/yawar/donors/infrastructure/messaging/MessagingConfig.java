package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology of this service (YAW-DOC-07 §8.2). The queue {@value DonationRecordedConsumer#QUEUE_NAME} is a quorum
 * queue bound to {@code yawar.events}; with it come {@code .retry} (30 s TTL, dead-letters back) and {@code .dlq} for
 * manual review after 5 attempts. Spring AMQP declares everything on startup.
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    @Bean
    Declarables donorsEventsQueues() {
        return ConsumerTopology.events(DonationRecordedConsumer.QUEUE_NAME, DonationRecordedMessage.EVENT_TYPE);
    }

    /** The commands other services send to this one, on {@code yawar.commands}: the same three queues. */
    @Bean
    Declarables donorsCommandsQueues() {
        return ConsumerTopology.commands(ResolveAudienceConsumer.QUEUE_NAME, ResolveAudienceMessage.EVENT_TYPE);
    }
}
