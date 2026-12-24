package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.platform.outbox.OutboxRelay;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;

/** The service starts against its real PostgreSQL, RabbitMQ, Redis and mail server: migrations, probes and the closed door. */
class MsNotificationsApplicationIT extends AbstractNotificationsIT {

    @Autowired Environment environment;
    @Autowired ApplicationContext context;

    @Test
    void flywayCreatedTheTablesOfThePlatform() {
        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = current_schema()").query(String.class).list();

        assertThat(tables).contains("outbox", "inbox");
    }

    /** Unlike ms-traceability, this service publishes what it sent. */
    @Test
    void theRelayOfTheOutboxIsOn() {
        assertThat(environment.getProperty("yawar.platform.outbox.relay-enabled", "true")).isEqualTo("true");
        assertThat(context.getBeanProvider(OutboxRelay.class).getIfAvailable()).isNotNull();
    }

    /** The inbox works without Redis and without the mail server, so neither takes the service out of the balancer. */
    @Test
    void onlyTheDatabaseAndTheBrokerDecideWhetherItIsReady() {
        assertThat(environment.getProperty("management.endpoint.health.group.ready.include"))
                .isEqualTo("readinessState,db,rabbit");
        assertThat(environment.getProperty("management.health.mail.enabled")).isEqualTo("false");
    }

    @Test
    void itRegistersWithItsOwnName() {
        assertThat(environment.getProperty("spring.application.name")).isEqualTo("ms-notifications");
    }

    @Test
    void theProbesAnswerWithoutAToken() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void theApiAsksForAToken() throws Exception {
        mvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/notifications")).andExpect(status().isUnauthorized());
    }

    @Test
    void whatIsNotListedIsDeniedToEverybody() throws Exception {
        // Denied before it is looked up: 403, not 404, even to an administrator.
        mvc.perform(get("/api/v1/nothing").with(as("administrator"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/notifications").with(as("administrator"))).andExpect(status().isForbidden());
    }

    @Test
    void theContractIsServedWithItsTitleAndTheKeycloakScheme() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("ms-notifications API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }
}
