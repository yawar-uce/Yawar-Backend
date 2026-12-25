package ec.yawar.analytics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-analytics (YAW-DOC-07 §7.3.8): keeps the history of the events of the other services to analyse it, shows the
 * indicators of the network and forecasts the weekly demand. Hexagonal layout: {@code domain} (no framework code) ←
 * {@code application} (use cases, ports) ← {@code infrastructure} (adapters) and {@code interfaces} (REST). Its
 * database is ClickHouse; it integrates with other services only through RabbitMQ (C-02).
 */
@SpringBootApplication
public class MsAnalyticsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsAnalyticsApplication.class, args);
    }
}
