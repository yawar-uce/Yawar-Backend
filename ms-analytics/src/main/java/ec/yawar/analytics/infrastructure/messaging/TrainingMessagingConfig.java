package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.model.TrainingQueue;
import ec.yawar.analytics.infrastructure.config.TrainingProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The queue of the trainings, what puts runs on it and what takes them. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TrainingProperties.class)
class TrainingMessagingConfig {

    @Bean
    TrainingQueue trainingQueue() {
        return new RabbitTrainingQueue();
    }
}
