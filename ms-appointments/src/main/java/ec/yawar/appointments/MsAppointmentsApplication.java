package ec.yawar.appointments;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-appointments (YAW-DOC-07 §7.3.2): donation points, slots with capacity, appointments and the recorded
 * donation. Hexagonal layout: {@code domain} (no framework code) ← {@code application} (use cases, ports) ←
 * {@code infrastructure} (adapters) and {@code interfaces} (REST). Integrates with other services only through
 * RabbitMQ (C-02).
 */
@SpringBootApplication
public class MsAppointmentsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsAppointmentsApplication.class, args);
    }
}
