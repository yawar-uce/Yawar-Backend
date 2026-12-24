package ec.yawar.platform.mongo;

import ec.yawar.platform.inbox.IdempotentInbox;
import ec.yawar.platform.outbox.MessageRelay;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.Purge;
import ec.yawar.platform.tracing.MdcTraceContextProvider;
import java.time.Clock;
import java.time.Duration;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.transaction.support.TransactionTemplate;

/** The shared contract against the MongoDB implementation (replica set of one node, MongoDB 8.0). */
class MongoOutboxInboxContractIT extends OutboxInboxContract {

    private final MongoFixture mongo = MongoFixture.database("contract_it");
    private final Clock clock = Clock.systemUTC();

    @Override
    Outbox outbox() {
        return new MongoOutbox(mongo.template(), mapper, new MdcTraceContextProvider(), clock);
    }

    @Override
    IdempotentInbox inbox() {
        return new MongoIdempotentInbox(mongo.template(), clock);
    }

    @Override
    MessageRelay relay(RabbitTemplate publisher) {
        return new MongoOutboxRelay(mongo.template(), publisher, codec, PRODUCER, 100, Duration.ofSeconds(5),
                Duration.ofSeconds(30), clock);
    }

    @Override
    Purge purge() {
        return new MongoPurge(mongo.template(), clock, Duration.ofDays(7), Duration.ofDays(30));
    }

    @Override
    TransactionTemplate tx() {
        return mongo.tx();
    }

    @Override
    long pending() {
        return mongo.template().count(Query.query(Criteria.where("pending").is(true)), MongoOutbox.COLLECTION);
    }

    @Override
    void clear() {
        mongo.clear();
    }
}
