package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.interfaces.cli.DemoDataCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The fictitious data: their settings and, only when it is asked for, the command that generates them. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DemoProperties.class)
class DemoConfig {

    /** Exists only in the run of the command: it generates, then closes the application and ends the process. */
    @Bean
    @ConditionalOnProperty(name = "yawar.analytics.demo.generate", havingValue = "true")
    DemoDataCommand demoDataCommand(DemoDataService demoData, ConfigurableApplicationContext context) {
        return new DemoDataCommand(demoData, () -> System.exit(SpringApplication.exit(context)));
    }
}
