package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** RabbitMQ topology of this service (YAW-DOC-07 §8.2). Spring AMQP declares everything on startup. */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

    /** Where the saga commands go. The queue behind it belongs to ms-inventory. */
    @Bean
    DirectExchange commandsExchange() {
        return ConsumerTopology.commands();
    }
}
