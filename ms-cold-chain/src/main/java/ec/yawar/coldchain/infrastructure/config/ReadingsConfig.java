package ec.yawar.coldchain.infrastructure.config;

import ec.yawar.coldchain.domain.ReadingLimits;
import ec.yawar.coldchain.domain.UnknownFridgePolicy;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the plain-Java domain rules to the configuration, and the one clock of the service. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReadingsProperties.class)
class ReadingsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    ReadingLimits readingLimits(ReadingsProperties p) {
        return new ReadingLimits(p.minTemperature(), p.maxTemperature(), p.maxFuture(), p.maxAge());
    }

    @Bean
    UnknownFridgePolicy unknownFridgePolicy(ReadingsProperties p) {
        return p.unknownFridge();
    }
}
