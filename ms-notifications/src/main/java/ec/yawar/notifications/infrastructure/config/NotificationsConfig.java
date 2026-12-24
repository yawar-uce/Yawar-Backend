package ec.yawar.notifications.infrastructure.config;

import java.time.Clock;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConfigurationPropertiesScan("ec.yawar.notifications")
class NotificationsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
