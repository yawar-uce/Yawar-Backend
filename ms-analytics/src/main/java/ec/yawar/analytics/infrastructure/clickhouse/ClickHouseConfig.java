package ec.yawar.analytics.infrastructure.clickhouse;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/** The only way to ClickHouse. There is no DataSource: nothing of Spring Boot or of the platform looks for one. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClickHouseProperties.class)
class ClickHouseConfig {

    @Bean
    ClickHouse clickHouse(ClickHouseProperties properties, ObjectMapper mapper) {
        return new ClickHouse(properties, mapper);
    }

    @Bean
    ClickHouseHealthIndicator clickHouseHealthIndicator(ClickHouse clickHouse) {
        return new ClickHouseHealthIndicator(clickHouse);
    }
}
