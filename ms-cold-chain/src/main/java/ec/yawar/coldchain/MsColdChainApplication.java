package ec.yawar.coldchain;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-cold-chain (YAW-DOC-07 §7.3.5, ADR-049): fridges, temperature readings as a time series, excursions and signal
 * loss. Hexagonal layout: {@code domain} (no framework code) ← {@code application} (use cases, ports) ←
 * {@code infrastructure} (adapters) and {@code interfaces} (REST). Domain events go out through the outbox to
 * RabbitMQ; readings travel from MQTT to Kafka (C-09), never between services over REST (C-02).
 */
@SpringBootApplication
public class MsColdChainApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsColdChainApplication.class, args);
    }
}
