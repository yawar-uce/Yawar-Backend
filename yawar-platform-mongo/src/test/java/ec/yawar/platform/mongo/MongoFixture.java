package ec.yawar.platform.mongo;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * One MongoDB for the integration tests of the module: a replica set of one node (transactions need one), started
 * once and stopped with the JVM. Each test class gets a database of its own.
 */
final class MongoFixture {

    /** The image of the local stack and of the chart. */
    static final String IMAGE = "mongo:8.0.40";

    private static final MongoDBContainer CONTAINER = new MongoDBContainer(IMAGE).withReplicaSet();
    private static MongoClient client;

    private final MongoTemplate template;
    private final TransactionTemplate tx;

    private MongoFixture(String database) {
        MongoDatabaseFactory factory = new SimpleMongoClientDatabaseFactory(client(), database);
        this.template = new MongoTemplate(factory);
        this.tx = new TransactionTemplate(new MongoTransactionManager(factory));
    }

    static MongoFixture database(String database) {
        return new MongoFixture(database);
    }

    static synchronized String uri() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return CONTAINER.getConnectionString();
    }

    private static synchronized MongoClient client() {
        if (client == null) {
            client = MongoClients.create(uri());
        }
        return client;
    }

    MongoTemplate template() {
        return template;
    }

    TransactionTemplate tx() {
        return tx;
    }

    /** Empties the database; the collections and their indexes stay. */
    void clear() {
        for (String collection : template.getCollectionNames()) {
            template.getCollection(collection).deleteMany(new org.bson.Document());
        }
    }
}
