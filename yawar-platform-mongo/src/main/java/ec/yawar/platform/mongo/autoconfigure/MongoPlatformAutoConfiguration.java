package ec.yawar.platform.mongo.autoconfigure;

import ec.yawar.platform.autoconfigure.YawarPlatformAutoConfiguration;
import ec.yawar.platform.autoconfigure.YawarPlatformProperties;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerRegistrar;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.ConsumerTopology;
import ec.yawar.platform.inbox.IdempotentInbox;
import ec.yawar.platform.mongo.MongoIdempotentInbox;
import ec.yawar.platform.mongo.MongoOutbox;
import ec.yawar.platform.mongo.MongoOutboxRelay;
import ec.yawar.platform.mongo.MongoPlatformIndexes;
import ec.yawar.platform.mongo.MongoPurge;
import ec.yawar.platform.outbox.MessageRelay;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.PlatformScheduler;
import ec.yawar.platform.outbox.Purge;
import ec.yawar.platform.support.PublisherConfirms;
import ec.yawar.platform.tracing.TraceContextProvider;
import java.time.Clock;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Wires the outbox, the relay, the inbox and the consumers of yawar-platform on MongoDB, for a service whose
 * database is MongoDB. It is the counterpart of the JDBC half of {@link YawarPlatformAutoConfiguration}, reads the
 * same {@code yawar.platform.*} properties and steps aside when the service already has an {@link Outbox} (a
 * PostgreSQL service, or one that brings its own).
 */
@AutoConfiguration(after = {YawarPlatformAutoConfiguration.class, MongoTransactionAutoConfiguration.class},
        afterName = {
                "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
                "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration"})
@ConditionalOnClass(MongoTemplate.class)
@ConditionalOnBean({MongoTemplate.class, PlatformTransactionManager.class})
@ConditionalOnMissingBean(Outbox.class)
@EnableConfigurationProperties(MongoPlatformProperties.class)
public class MongoPlatformAutoConfiguration {

    static final String INDEXES = "yawarMongoPlatformIndexes";

    private static Clock clock(ObjectProvider<Clock> clock) {
        return clock.getIfAvailable(Clock::systemUTC);
    }

    /** The collections and their indexes exist before anything writes or reads them. */
    @Bean(name = INDEXES, initMethod = "ensure")
    MongoPlatformIndexes yawarMongoPlatformIndexes(MongoTemplate mongo) {
        return new MongoPlatformIndexes(mongo);
    }

    @Bean
    @DependsOn(INDEXES)
    Outbox yawarMongoOutbox(MongoTemplate mongo, ObjectMapper mapper, TraceContextProvider traceContextProvider,
                            ObjectProvider<Clock> clock) {
        return new MongoOutbox(mongo, mapper, traceContextProvider, clock(clock));
    }

    @Bean
    @ConditionalOnMissingBean
    @DependsOn(INDEXES)
    IdempotentInbox yawarMongoInbox(MongoTemplate mongo, ObjectProvider<Clock> clock) {
        return new MongoIdempotentInbox(mongo, clock(clock));
    }

    @Bean
    @ConditionalOnMissingBean
    Purge yawarMongoPurge(MongoTemplate mongo, ObjectProvider<Clock> clock, YawarPlatformProperties properties) {
        return new MongoPurge(mongo, clock(clock), properties.outbox().retention(), properties.inbox().retention());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(RabbitTemplate.class)
    static class MessagingConfiguration {

        /** Both exchanges always exist, so publishing never fails because no consumer declared them yet. */
        @Bean
        Declarables yawarMongoExchanges() {
            return new Declarables(ConsumerTopology.events(), ConsumerTopology.commands());
        }

        /** Separate from the template of the service: mandatory publishes, so unroutable messages come back. */
        private static RabbitTemplate platformTemplate(RabbitTemplate serviceTemplate) {
            return PublisherConfirms.mandatoryTemplate(serviceTemplate.getConnectionFactory());
        }

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "yawar.platform.outbox", name = "relay-enabled", matchIfMissing = true)
        MessageRelay yawarMongoOutboxRelay(MongoTemplate mongo, RabbitTemplate rabbitTemplate, EnvelopeCodec codec,
                                           YawarPlatformProperties properties, MongoPlatformProperties mongoProperties,
                                           Environment environment, ObjectProvider<Clock> clock) {
            YawarPlatformProperties.Outbox outbox = properties.outbox();
            return new MongoOutboxRelay(mongo, platformTemplate(rabbitTemplate), codec,
                    environment.getProperty("spring.application.name", "unknown-service"), outbox.batchSize(),
                    outbox.confirmTimeout(), mongoProperties.lease(), clock(clock));
        }

        @Bean
        @ConditionalOnMissingBean
        PlatformScheduler yawarMongoPlatformScheduler(ObjectProvider<MessageRelay> relay, Purge purge,
                                                      YawarPlatformProperties properties) {
            return new PlatformScheduler(relay.getIfAvailable(), purge, properties.outbox().pollInterval(),
                    properties.outbox().purgeInterval());
        }

        @Bean
        @ConditionalOnMissingBean
        ConsumerSupport yawarMongoConsumerSupport(IdempotentInbox inbox,
                                                  PlatformTransactionManager transactionManager,
                                                  EnvelopeCodec codec, TraceContextProvider traceContextProvider,
                                                  RabbitTemplate rabbitTemplate,
                                                  YawarPlatformProperties properties) {
            return new ConsumerSupport(inbox, new TransactionTemplate(transactionManager), codec,
                    traceContextProvider, platformTemplate(rabbitTemplate), properties.consumer().maxAttempts(),
                    properties.outbox().confirmTimeout());
        }

        @Bean
        @ConditionalOnMissingBean
        ConsumerRegistrar yawarMongoConsumerRegistrar(ObjectProvider<BaseConsumer> consumers) {
            return new ConsumerRegistrar(consumers.orderedStream().toList());
        }
    }
}
