package ec.yawar.platform.mongo.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ec.yawar.platform.autoconfigure.YawarPlatformAutoConfiguration;
import ec.yawar.platform.inbox.ConsumerRegistrar;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.IdempotentInbox;
import ec.yawar.platform.mongo.MongoIdempotentInbox;
import ec.yawar.platform.mongo.MongoOutbox;
import ec.yawar.platform.mongo.MongoOutboxRelay;
import ec.yawar.platform.mongo.MongoPlatformIndexes;
import ec.yawar.platform.mongo.MongoPurge;
import ec.yawar.platform.mongo.TestContainers;
import ec.yawar.platform.outbox.MessageRelay;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.PlatformScheduler;
import ec.yawar.platform.outbox.Purge;
import org.junit.jupiter.api.Test;
import org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** What the module puts in the context of a service, with a real MongoDB replica set and a real RabbitMQ. */
class MongoPlatformAutoConfigurationIT {

    private final ApplicationContextRunner withoutDatabase = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, MongoAutoConfiguration.class,
                    DataMongoAutoConfiguration.class, TransactionAutoConfiguration.class,
                    RabbitAutoConfiguration.class, YawarPlatformAutoConfiguration.class,
                    MongoTransactionAutoConfiguration.class, MongoPlatformAutoConfiguration.class))
            .withPropertyValues("spring.application.name=autoconfig-it",
                    "spring.rabbitmq.addresses=" + TestContainers.amqpUri(),
                    "spring.rabbitmq.publisher-confirm-type=correlated",
                    "spring.rabbitmq.publisher-returns=true");

    private ApplicationContextRunner service(String database) {
        return withoutDatabase.withPropertyValues("spring.mongodb.uri=" + TestContainers.mongoUri(database));
    }

    @Test
    void aMongoServiceGetsTheOutboxTheRelayTheInboxAndTheConsumers() {
        service("autoconfig_all").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).getBean(Outbox.class).isExactlyInstanceOf(MongoOutbox.class);
            assertThat(ctx).getBean(IdempotentInbox.class).isExactlyInstanceOf(MongoIdempotentInbox.class);
            assertThat(ctx).getBean(MessageRelay.class).isExactlyInstanceOf(MongoOutboxRelay.class);
            assertThat(ctx).getBean(Purge.class).isExactlyInstanceOf(MongoPurge.class);
            assertThat(ctx).hasSingleBean(PlatformScheduler.class).hasSingleBean(ConsumerRegistrar.class);
            assertThat(ctx.getBean(ConsumerSupport.class).inbox()).isSameAs(ctx.getBean(IdempotentInbox.class));
            assertThat(ctx.getBean(PlatformScheduler.class).isRunning()).as("the scheduler runs").isTrue();
        });
    }

    @Test
    void theTransactionManagerIsTheOneOfMongoAndTransactionsWork() {
        service("autoconfig_tx").run(ctx -> {
            assertThat(ctx).getBean(PlatformTransactionManager.class)
                    .isExactlyInstanceOf(MongoTransactionManager.class);
            assertThat(ctx).hasSingleBean(TransactionTemplate.class);
        });
    }

    @Test
    void theIndexesExistWhenTheServiceHasStarted() {
        service("autoconfig_indexes").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(MongoTemplate.class).indexOps(MongoOutbox.COLLECTION).getIndexInfo())
                    .extracting(IndexInfo::getName)
                    .contains(MongoPlatformIndexes.OUTBOX_PENDING, MongoPlatformIndexes.OUTBOX_PUBLISHED);
        });
    }

    @Test
    void itStartsWithoutAnyJdbcClassOnTheClasspath() {
        service("autoconfig_nojdbc")
                .withClassLoader(new FilteredClassLoader("org.springframework.jdbc", "javax.sql", "org.flywaydb",
                        "org.postgresql"))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).getBean(Outbox.class).isExactlyInstanceOf(MongoOutbox.class);
                    assertThat(ctx).hasSingleBean(MessageRelay.class).hasSingleBean(ConsumerSupport.class);
                });
    }

    @Test
    void aServiceThatOnlyConsumesCanSwitchTheRelayOff() {
        service("autoconfig_norelay").withPropertyValues("yawar.platform.outbox.relay-enabled=false").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(MessageRelay.class);
            assertThat(ctx).hasSingleBean(Outbox.class).hasSingleBean(ConsumerSupport.class)
                    .hasSingleBean(PlatformScheduler.class);
        });
    }

    @Test
    void theLeaseOfTheRelayIsConfigurableAndMustOutliveTheConfirmTimeout() {
        service("autoconfig_lease").run(ctx ->
                assertThat(ctx.getBean(MongoPlatformProperties.class).lease()).hasSeconds(30));
        service("autoconfig_lease").withPropertyValues("yawar.platform.mongo.lease=5s").run(ctx ->
                assertThat(ctx).getFailure().rootCause().hasMessageContaining("lease"));
    }

    @Test
    void anOutboxOfTheServiceItselfReplacesTheWholeMongoHalf() {
        Outbox own = mock(Outbox.class);
        service("autoconfig_own").withBean("ownOutbox", Outbox.class, () -> own).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).getBean(Outbox.class).isSameAs(own);
            assertThat(ctx).doesNotHaveBean(MessageRelay.class).doesNotHaveBean(IdempotentInbox.class);
        });
    }

    @Test
    void withoutMongoNothingOfTheMongoHalfIsCreated() {
        withoutDatabase.withClassLoader(new FilteredClassLoader(MongoTemplate.class)).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(Outbox.class).doesNotHaveBean(MessageRelay.class)
                    .doesNotHaveBean(PlatformScheduler.class);
        });
    }
}
