package ec.yawar.coldchain.infrastructure.config;

import ec.yawar.coldchain.domain.ExcursionRule;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the excursion rule to {@code yawar.coldchain.excursion.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ExcursionProperties.class)
class ExcursionConfig {

    @Bean
    ExcursionRule excursionRule(ExcursionProperties p) {
        return new ExcursionRule(p.alertAfter(), p.allowedTime(), p.lateAfter(), p.lookback(), p.maxSpan());
    }
}
