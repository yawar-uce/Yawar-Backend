package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.model.TrainingQueue;
import ec.yawar.analytics.application.model.TrainingService;
import ec.yawar.analytics.application.publication.PublicationRelay;
import ec.yawar.analytics.infrastructure.config.TrainingProperties;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.ConsumerTopology;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The queue of the trainings, what puts runs on it and what takes them. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(TrainingProperties.class)
class TrainingMessagingConfig {

    /**
     * {@code analytics.training}, with its retry and dead letter queues, bound to the command {@code analytics.train}.
     * It has a single active consumer: the broker hands its messages to one replica only, and to the next one when
     * that replica goes away. That is what makes the trainings run one at a time without any lock in a database.
     */
    @Bean
    Declarables analyticsTrainingTopology() {
        Declarables topology = ConsumerTopology.commands(RabbitTrainingQueue.QUEUE, RabbitTrainingQueue.COMMAND);
        topology.getDeclarablesByType(Queue.class).stream()
                .filter(queue -> queue.getName().equals(RabbitTrainingQueue.QUEUE))
                .forEach(queue -> queue.addArgument("x-single-active-consumer", true));
        return topology;
    }

    @Bean
    TrainingQueue trainingQueue(ConnectionFactory connectionFactory, EnvelopeCodec codec,
            TrainingProperties properties) {
        return new RabbitTrainingQueue(connectionFactory, codec, properties.confirmTimeout());
    }

    @Bean
    TrainingConsumer trainingConsumer(TrainingService training, EnvelopeCodec codec,
            ConnectionFactory connectionFactory, TrainingProperties properties, PublicationRelay relay) {
        return new TrainingConsumer(training, codec, new ConfirmedDeadLetters(connectionFactory,
                properties.confirmTimeout(), RabbitTrainingQueue.QUEUE), relay);
    }
}
