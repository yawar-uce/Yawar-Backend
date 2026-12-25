package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.ingest.EventIngestion;
import ec.yawar.analytics.application.ingest.EventReading;
import ec.yawar.analytics.application.ingest.EventSource;
import ec.yawar.platform.envelope.EnvelopeCodec;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The queue of events of ms-analytics and what reads it. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IngestionProperties.class)
class MessagingConfig {

    @Bean
    DeadLetters deadLetters(ConnectionFactory connectionFactory, IngestionProperties properties) {
        return new ConfirmedDeadLetters(connectionFactory, properties.confirmTimeout());
    }

    @Bean
    BatchHandler batchHandler(EnvelopeCodec codec, IngestionProperties properties, DeadLetters deadLetters) {
        return new BatchHandler(codec, properties, deadLetters, time -> Thread.sleep(time.toMillis()));
    }

    @Bean
    RabbitEventSource eventSource(ConnectionFactory connectionFactory, IngestionProperties properties,
                                  BatchHandler handler) {
        return new RabbitEventSource(connectionFactory, properties, handler);
    }

    @Bean
    EventReading eventReading(EventSource source, EventIngestion ingestion) {
        return new EventReading(source, ingestion);
    }
}
