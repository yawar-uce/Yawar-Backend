package ec.yawar.inventory.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology of this service (YAW-DOC-07 §8.2). Each queue is a quorum queue with its {@code .retry} (30 s TTL,
 * dead-letters back) and {@code .dlq} (after 5 attempts, or at once for a message that can never succeed). Spring AMQP
 * declares everything on startup.
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    /** {@code inventory.events} ← {@code yawar.events}: the donation and the two excursion events. */
    @Bean
    Declarables inventoryEventsQueues() {
        return ConsumerTopology.events(InventoryEventsConsumer.QUEUE, InventoryEventsConsumer.DONATION_RECORDED,
                InventoryEventsConsumer.EXCURSION_DETECTED, InventoryEventsConsumer.EXCURSION_CLOSED);
    }

    /**
     * {@code inventory.commands} ← {@code yawar.commands}: the saga commands, with a single active consumer so that
     * the commands of one reservation are handled in order whatever the number of replicas (§7.3.3).
     */
    @Bean
    Declarables inventoryCommandsQueues() {
        Declarables declarables = ConsumerTopology.commands(InventoryCommandsConsumer.QUEUE,
                InventoryCommandsConsumer.RESERVE, InventoryCommandsConsumer.RELEASE,
                InventoryCommandsConsumer.DISPATCH, InventoryCommandsConsumer.DELIVER);
        declarables.getDeclarablesByType(Queue.class).stream()
                .filter(queue -> InventoryCommandsConsumer.QUEUE.equals(queue.getName()))
                .forEach(queue -> queue.addArgument("x-single-active-consumer", true));
        return declarables;
    }
}
