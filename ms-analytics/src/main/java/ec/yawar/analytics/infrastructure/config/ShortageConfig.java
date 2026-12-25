package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.model.ShortageSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** {@code yawar.analytics.demo.publish-shortages}: false unless it says true. */
@Configuration(proxyBeanMethods = false)
class ShortageConfig {

    static final String PUBLISH_DEMO_SHORTAGES = "yawar.analytics.demo.publish-shortages";

    @Bean
    ShortageSettings shortageSettings(Environment environment) {
        return () -> environment.getProperty(PUBLISH_DEMO_SHORTAGES, Boolean.class, false);
    }
}
