package ec.yawar.analytics.infrastructure.clickhouse;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import tools.jackson.databind.ObjectMapper;

/** The only way to ClickHouse. There is no DataSource: nothing of Spring Boot or of the platform looks for one. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClickHouseProperties.class)
class ClickHouseConfig {

    /** Where the migrations of the service are, inside the jar. `classpath*`: no file yet is an empty list, not an error. */
    static final String MIGRATIONS = "classpath*:db/clickhouse/V*.sql";

    @Bean
    ClickHouse clickHouse(ClickHouseProperties properties, ObjectMapper mapper) {
        return new ClickHouse(properties, mapper);
    }

    @Bean
    ClickHouseHealthIndicator clickHouseHealthIndicator(ClickHouse clickHouse) {
        return new ClickHouseHealthIndicator(clickHouse);
    }

    /**
     * The schema is brought up to date while the service starts, before anything reads or writes: without ClickHouse
     * the service does not start, and Kubernetes starts it again.
     */
    @Bean(initMethod = "migrate")
    ClickHouseMigrator clickHouseMigrator(ClickHouse clickHouse, ResourcePatternResolver resources) {
        List<Migration> migrations = new ArrayList<>();
        try {
            for (Resource file : resources.getResources(MIGRATIONS)) {
                migrations.add(Migration.parse(file.getFilename(), file.getContentAsString(StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("The migrations of ClickHouse cannot be read", e);
        }
        return new ClickHouseMigrator(clickHouse, ClickHouseMigrator.HISTORY, migrations);
    }
}
