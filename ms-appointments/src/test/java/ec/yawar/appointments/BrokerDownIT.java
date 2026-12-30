package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/**
 * RabbitMQ down: the outbox keeps the events, so the service stays in the balancer and keeps answering (ADR-048). The
 * database down: it cannot answer, so it leaves. PostgreSQL and RabbitMQ are of this class alone, because it stops them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Testcontainers
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BrokerDownIT {

    private static final String BOOKED = "appointments.appointment.booked";
    private static final String LISTENER = "it.broker-down";
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("appointments_db");

    @Container
    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    @MockitoBean JwtDecoder jwtDecoder;
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;
    @Autowired HealthEndpoint health;
    @Autowired MeterRegistry meters;

    @Test
    @Order(1)
    void withTheBrokerDownItStaysReadyAcceptsABookingAndPublishesItWhenTheBrokerIsBack() throws Exception {
        admin.declareQueue(new Queue(LISTENER, true));
        admin.declareBinding(new Binding(LISTENER, Binding.DestinationType.QUEUE, "yawar.events", BOOKED, null));
        UUID slot = aFreeSlot();
        String donor = anEligibleDonor();
        ready(200);
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(connections()).isPositive());

        rabbitmqctl("stop_app");
        String appointment;
        try {
            // Whoever watches the broker still sees it: the general health and the gauge of the connections.
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(connections()).isZero());
            assertThat(health.healthForPath("rabbit").getStatus()).isEqualTo(Status.DOWN);
            ready(200);

            appointment = book(donor, slot);

            // The relay has tried, and the event is still waiting in the outbox.
            await().atMost(PATIENCE).untilAsserted(() -> assertThat(outboxRow(appointment))
                    .satisfies(row -> assertThat((Integer) row.get("attempts")).isPositive())
                    .containsEntry("published", false));
            ready(200);
        } finally {
            rabbitmqctl("start_app");
        }

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(outboxRow(appointment)).containsEntry("published", true));
        Message received = rabbit.receive(LISTENER, 10_000);
        assertThat(received).isNotNull();
        assertThat(new String(received.getBody(), StandardCharsets.UTF_8)).contains(appointment);
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(connections()).isPositive());
        assertThat(health.healthForPath("rabbit").getStatus()).isEqualTo(Status.UP);
    }

    /** The last one: the database does not come back. */
    @Test
    @Order(2)
    void withTheDatabaseDownItIsNotReady() throws Exception {
        ready(200);

        POSTGRES.stop();

        ready(503);
        mvc.perform(get("/health/live")).andExpect(status().isOk());
    }

    private void ready(int expected) throws Exception {
        assertThat(mvc.perform(get("/health/ready")).andReturn().getResponse().getStatus())
                .as("status of /health/ready").isEqualTo(expected);
    }

    private double connections() {
        return meters.get("rabbitmq.connections").gauge().value();
    }

    /** {@code stop_app} closes the AMQP port and keeps the container, so the mapped port is the same afterwards. */
    private static void rabbitmqctl(String command) throws Exception {
        ExecResult result = RABBIT.execInContainer("rabbitmqctl", command);
        assertThat(result.getExitCode()).as(command + ": " + result.getStderr()).isZero();
    }

    private Map<String, Object> outboxRow(String appointment) {
        return jdbc.sql("SELECT published_at IS NOT NULL AS published, attempts FROM outbox "
                + "WHERE event_type = ? AND aggregate_id = ?").params(BOOKED, appointment).query().singleRow();
    }

    private String book(String donor, UUID slot) throws Exception {
        String location = mvc.perform(post("/api/v1/appointments")
                        .with(jwt().jwt(j -> j.subject(donor)).authorities(new SimpleGrantedAuthority("ROLE_donor")))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"slotId\":\"" + slot + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }

    /** As the consumer of ms-donors would have written it. */
    private String anEligibleDonor() {
        String user = UUID.randomUUID().toString();
        jdbc.sql("INSERT INTO eligibility (donor_id, user_id, eligible, next_date, profile_complete, aggregate_version) "
                + "VALUES (?, ?, true, NULL, true, 1)").params(UUID.randomUUID(), user).update();
        return user;
    }

    private UUID aFreeSlot() throws Exception {
        mvc.perform(post("/api/v1/donation-points")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_recruitment")))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"type": "FIXED", "name": "Banco central", "address": "Av. Colombia y Elia Liut",
                                 "lat": -0.2102, "lon": -78.5043, "schedules": [{"dayOfWeek": "MONDAY",
                                 "opens": "14:00", "closes": "16:00", "slotMinutes": 60, "capacity": 4}]}
                                """))
                .andExpect(status().isCreated());
        return jdbc.sql("SELECT id FROM slot ORDER BY starts_at DESC LIMIT 1").query(UUID.class).single();
    }
}
