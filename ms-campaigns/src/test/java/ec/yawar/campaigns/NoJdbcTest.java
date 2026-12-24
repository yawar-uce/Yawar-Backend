package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.ClassUtils;

/**
 * ms-campaigns has no relational database. With a JDBC library on the classpath Spring Boot would look for a
 * DataSource at startup and the PostgreSQL half of yawar-platform would wake up; this test fails first.
 */
class NoJdbcTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "org.springframework.jdbc.core.JdbcTemplate",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "com.zaxxer.hikari.HikariDataSource",
            "org.postgresql.Driver",
            "org.flywaydb.core.Flyway",
            "jakarta.persistence.EntityManager"})
    void noRelationalLibraryIsOnTheClasspath(String className) {
        assertThat(ClassUtils.isPresent(className, getClass().getClassLoader())).as(className).isFalse();
    }

    @Test
    void theMongoHalfOfThePlatformIsOnTheClasspath() {
        assertThat(ClassUtils.isPresent("ec.yawar.platform.mongo.MongoOutbox", getClass().getClassLoader())).isTrue();
    }
}
