package ec.yawar.campaigns;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ms-campaigns (YAW-DOC-07 §7.3.7): donation campaigns for a blood type that is running short, from the draft that a
 * stock alert or a shortage forecast opens to the invitations and their results. Hexagonal layout: {@code domain} (no
 * framework code) ← {@code application} (use cases, ports) ← {@code infrastructure} (adapters) and {@code interfaces}
 * (REST). Its database is MongoDB; it integrates with other services only through RabbitMQ (C-02).
 */
@SpringBootApplication
public class MsCampaignsApplication {

    public static void main(String[] args) {
        SpringApplication.run(MsCampaignsApplication.class, args);
    }
}
