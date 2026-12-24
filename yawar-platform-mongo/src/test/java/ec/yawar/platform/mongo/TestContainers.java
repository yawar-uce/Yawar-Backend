package ec.yawar.platform.mongo;

/** The addresses of the shared test containers, for the tests that start a Spring context in another package. */
public final class TestContainers {

    private TestContainers() {
    }

    /** Connection string of one database of the shared MongoDB replica set. */
    public static String mongoUri(String database) {
        String base = MongoFixture.uri();
        return base + (base.endsWith("/") ? "" : "/") + database;
    }

    /** {@code amqp://user:password@host:port} of the shared RabbitMQ. */
    public static String amqpUri() {
        return RabbitFixture.amqpUri();
    }
}
