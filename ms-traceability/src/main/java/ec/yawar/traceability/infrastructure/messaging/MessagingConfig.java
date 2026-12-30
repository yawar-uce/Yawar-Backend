package ec.yawar.traceability.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code traceability.events} ← every domain event of {@code yawar.events}: a quorum queue with its {@code .retry} (30 s)
 * and {@code .dlq} (after 5 attempts, or at once for a message that is not an envelope).
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    @Bean
    Declarables domainEventsQueues() {
        return ConsumerTopology.events(DomainEventsConsumer.QUEUE, "donors.#", "appointments.#", "inventory.#",
                "coldchain.#", "distribution.#", "notifications.#", "campaigns.#", "analytics.#");
    }
}
