package ec.yawar.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.ClassUtils;

/**
 * ms-analytics has no relational database: ClickHouse is reached over HTTP. With a JDBC library on the classpath Spring
 * Boot would look for a DataSource at startup and the PostgreSQL half of yawar-platform (outbox, inbox and their
 * tables) would wake up; this test fails first. MongoDB belongs to ms-campaigns alone.
 */
class NoJdbcTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "org.springframework.jdbc.core.JdbcTemplate",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "com.zaxxer.hikari.HikariDataSource",
            "org.postgresql.Driver",
            "org.flywaydb.core.Flyway",
            "jakarta.persistence.EntityManager",
            "com.mongodb.client.MongoClient",
            "ec.yawar.platform.mongo.MongoOutbox"})
    void noOtherDatabaseLibraryIsOnTheClasspath(String className) {
        assertThat(ClassUtils.isPresent(className, getClass().getClassLoader())).as(className).isFalse();
    }

    @Test
    void theEnvelopeAndTheTopologyOfThePlatformAreOnTheClasspath() {
        assertThat(ClassUtils.isPresent("ec.yawar.platform.envelope.Envelope", getClass().getClassLoader())).isTrue();
        assertThat(ClassUtils.isPresent("ec.yawar.platform.inbox.ConsumerTopology", getClass().getClassLoader())).isTrue();
    }
}
