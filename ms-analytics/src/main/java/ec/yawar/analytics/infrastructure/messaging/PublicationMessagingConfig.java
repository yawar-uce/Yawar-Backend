package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.publication.EventPublisher;
import ec.yawar.analytics.infrastructure.config.PublicationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** How the events of the service leave it. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PublicationProperties.class)
class PublicationMessagingConfig {

    @Bean
    EventPublisher eventPublisher() {
        return new RabbitEventPublisher();
    }
}
