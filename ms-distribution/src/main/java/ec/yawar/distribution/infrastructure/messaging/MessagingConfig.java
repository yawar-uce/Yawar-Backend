package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology of this service (YAW-DOC-07 §8.2). The queue is a quorum queue with its {@code .retry} (30 s TTL,
 * dead-letters back) and {@code .dlq} (after 5 attempts, or at once for a message that can never succeed). Spring AMQP
 * declares everything on startup.
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    /** Where the saga commands go. The queue behind it belongs to ms-inventory. */
    @Bean
    DirectExchange commandsExchange() {
        return ConsumerTopology.commands();
    }

    /** {@code distribution.inventory-events} ← {@code yawar.events}: the answers of ms-inventory. */
    @Bean
    Declarables inventoryEventsQueues() {
        return ConsumerTopology.events(InventoryEventsConsumer.QUEUE, InventoryEventsConsumer.UNITS_RESERVED,
                InventoryEventsConsumer.RESERVATION_REJECTED, InventoryEventsConsumer.DISPATCH_CONFIRMED,
                InventoryEventsConsumer.UNITS_DELIVERED, InventoryEventsConsumer.COMMAND_REJECTED,
                InventoryEventsConsumer.RESERVATION_RELEASED, InventoryEventsConsumer.UNIT_BLOCKED,
                InventoryEventsConsumer.UNIT_DISCARDED);
    }
}
