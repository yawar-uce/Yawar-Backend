package ec.yawar.appointments.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology of this service (YAW-DOC-07 §8.2). The queue {@value EligibilityChangedConsumer#QUEUE} is a
 * quorum queue bound to {@code yawar.events}; with it come {@code .retry} (30 s TTL, dead-letters back) and
 * {@code .dlq} for manual review after 5 attempts. Spring AMQP declares everything on startup.
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    @Bean
    Declarables appointmentsEventsQueues() {
        return ConsumerTopology.events(EligibilityChangedConsumer.QUEUE, EligibilityChangedMessage.EVENT_TYPE);
    }
}
