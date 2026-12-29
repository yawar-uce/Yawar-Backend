package ec.yawar.platform.mongo;

import ec.yawar.platform.inbox.IdempotentInbox;
import ec.yawar.platform.inbox.InboxStore;
import ec.yawar.platform.outbox.Housekeeping;
import ec.yawar.platform.outbox.JdbcOutbox;
import ec.yawar.platform.outbox.MessageRelay;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxRelay;
import ec.yawar.platform.outbox.Purge;
import ec.yawar.platform.tracing.MdcTraceContextProvider;
import java.time.Duration;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The shared contract against the PostgreSQL implementation of yawar-platform, with its own migration: the
 * reference the MongoDB implementation is compared with.
 */
class PostgresOutboxInboxContractIT extends OutboxInboxContract {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    private static JdbcClient jdbc;
    private static TransactionTemplate tx;

    private static synchronized void start() {
        if (jdbc != null) {
            return;
        }
        POSTGRES.start();
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/yawar-platform").load().migrate();
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jdbc = JdbcClient.create(dataSource);
    }

    PostgresOutboxInboxContractIT() {
        start();
    }

    @Override
    Outbox outbox() {
        return new JdbcOutbox(jdbc, mapper, new MdcTraceContextProvider());
    }

    @Override
    IdempotentInbox inbox() {
        return new InboxStore(jdbc);
    }

    @Override
    MessageRelay relay(RabbitTemplate publisher) {
        return new OutboxRelay(jdbc, tx, publisher, codec, PRODUCER, 100, Duration.ofSeconds(5));
    }

    @Override
    Purge purge() {
        return new Housekeeping(jdbc, tx, Duration.ofDays(7), Duration.ofDays(30));
    }

    @Override
    TransactionTemplate tx() {
        return tx;
    }

    @Override
    long pending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    @Override
    void clear() {
        jdbc.sql("TRUNCATE outbox, inbox").update();
    }
}
