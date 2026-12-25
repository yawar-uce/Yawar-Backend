package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.publication.EventPublisher;
import ec.yawar.analytics.infrastructure.config.PublicationProperties;
import ec.yawar.platform.envelope.EnvelopeCodec;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** How the events of the service leave it. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PublicationProperties.class)
class PublicationMessagingConfig {

    @Bean
    EventPublisher eventPublisher(ConnectionFactory connectionFactory, EnvelopeCodec codec,
            PublicationProperties properties) {
        return new RabbitEventPublisher(connectionFactory, codec, properties.confirmTimeout());
    }
}
