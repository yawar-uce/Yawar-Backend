package ec.yawar.traceability;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-traceability (YAW-DOC-07 §7.3.9): the append-only ledger of every domain event and, built from it, the chain of
 * each blood unit. Hexagonal layout: {@code domain} (no framework code) ← {@code application} (use cases, ports) ←
 * {@code infrastructure} (adapters) and {@code interfaces} (REST). It only listens: it publishes nothing and calls no
 * other service (C-02).
 */
@SpringBootApplication
public class MsTraceabilityApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsTraceabilityApplication.class, args);
    }
}
