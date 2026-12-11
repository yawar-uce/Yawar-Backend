package ec.yawar.appointments.infrastructure;

import ec.yawar.appointments.domain.SlotGenerator;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SlotGenerationConfig {

    @Bean
    SlotGenerator slotGenerator(Clock clock) {
        return new SlotGenerator(clock);
    }
}
