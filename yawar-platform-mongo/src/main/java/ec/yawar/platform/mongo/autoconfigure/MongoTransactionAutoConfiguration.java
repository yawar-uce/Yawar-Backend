package ec.yawar.platform.mongo.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;

/**
 * The transaction manager of a MongoDB service. Spring Boot creates none for MongoDB, and without one neither
 * {@code @Transactional} nor the outbox work.
 */
@AutoConfiguration(
        afterName = "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
        beforeName = "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration")
public class MongoTransactionAutoConfiguration {
}
