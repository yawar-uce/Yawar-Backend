package ec.yawar.distribution.infrastructure.config;

import ec.yawar.distribution.application.DistributionSettings;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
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

    @Bean
    DistributionSettings distributionSettings(
            @Value("${yawar.distribution.dispatcher.max-in-flight:5}") int maxInFlight,
            @Value("${yawar.distribution.dispatcher.aging-step:15m}") Duration agingStep,
            @Value("${yawar.distribution.saga.max-attempts:3}") int maxAttempts) {
        return new DistributionSettings(maxInFlight, agingStep, maxAttempts);
    }
}
