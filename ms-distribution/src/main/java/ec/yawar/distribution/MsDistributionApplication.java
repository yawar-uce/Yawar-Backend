package ec.yawar.distribution;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-distribution (YAW-DOC-07 §7.3.4): blood requests of the hospitals and the saga that reserves, dispatches and
 * delivers their units with ms-inventory. Hexagonal layout: {@code domain} (no framework code) ← {@code application}
 * (use cases, ports) ← {@code infrastructure} (adapters) and {@code interfaces} (REST). Integrates with other services
 * only through RabbitMQ (C-02).
 */
@SpringBootApplication
public class MsDistributionApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsDistributionApplication.class, args);
    }
}
