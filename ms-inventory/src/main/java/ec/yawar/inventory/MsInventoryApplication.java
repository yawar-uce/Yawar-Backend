package ec.yawar.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-inventory (YAW-DOC-07 §7.3.3): blood units, their lifecycle, FEFO reservations and stock. Hexagonal layout:
 * {@code domain} (no framework code) ← {@code application} (use cases, ports) ← {@code infrastructure} (adapters) and
 * {@code interfaces} (REST). Integrates with other services only through RabbitMQ (C-02).
 */
@SpringBootApplication
public class MsInventoryApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsInventoryApplication.class, args);
    }
}
