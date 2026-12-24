package ec.yawar.platform.mongo.autoconfigure;

import ec.yawar.platform.autoconfigure.YawarPlatformAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Wires the outbox, the relay, the inbox and the consumers of yawar-platform on MongoDB, for a service whose
 * database is MongoDB.
 */
@AutoConfiguration(after = {YawarPlatformAutoConfiguration.class, MongoTransactionAutoConfiguration.class},
        afterName = {
                "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
                "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration"})
@EnableConfigurationProperties(MongoPlatformProperties.class)
public class MongoPlatformAutoConfiguration {
}
