package ec.yawar.inventory.infrastructure.config;

import ec.yawar.inventory.application.InventorySettings;
import ec.yawar.inventory.application.InventorySettings.ColdChainAction;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The clock, the settings of the use cases ({@code yawar.inventory.*}) and scheduling for the two jobs. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class InventoryConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    InventorySettings inventorySettings(
            @Value("${yawar.inventory.reservation.ttl:30m}") Duration reservationTtl,
            @Value("${yawar.inventory.cold-chain.action:QUARANTINE}") ColdChainAction coldChainAction,
            @Value("${yawar.inventory.stock.expiring-days:7}") int expiringDays,
            @Value("${yawar.inventory.expiry.batch-size:200}") int batchSize) {
        return new InventorySettings(reservationTtl, coldChainAction, Duration.ofDays(expiringDays), batchSize);
    }
}
