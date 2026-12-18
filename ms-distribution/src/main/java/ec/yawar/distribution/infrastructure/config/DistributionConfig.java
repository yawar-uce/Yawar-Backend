package ec.yawar.distribution.infrastructure.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The clock, the settings of the use cases ({@code yawar.distribution.*}) and scheduling for the two jobs. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class DistributionConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
