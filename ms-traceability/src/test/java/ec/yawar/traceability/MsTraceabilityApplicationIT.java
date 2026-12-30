package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.core.env.Environment;

/** The service starts against a real PostgreSQL and RabbitMQ: migrations, probes and the closed door. */
class MsTraceabilityApplicationIT extends AbstractTraceabilityIT {

    @Autowired Environment environment;
    @Autowired HealthEndpoint health;
    @Autowired HealthEndpointGroups healthGroups;

    @Test
    void flywayCreatedTheTablesOfThePlatform() {
        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = current_schema()").query(String.class).list();

        assertThat(tables).contains("outbox", "inbox");
    }

    @Test
    void theRelayOfTheOutboxIsOff() {
        assertThat(environment.getProperty("yawar.platform.outbox.relay-enabled")).isEqualTo("false");
    }

    @Test
    void itRegistersWithItsOwnName() {
        assertThat(environment.getProperty("spring.application.name")).isEqualTo("ms-traceability");
    }

    /** RabbitMQ down delays the events, it does not stop the API (ADR-048); the general health still reports it. */
    @Test
    void theDatabaseDecidesWhetherItIsReadyAndTheBrokerDoesNot() {
        assertThat(healthGroups.get("ready").isMember("db")).as("db in the group ready").isTrue();
        assertThat(healthGroups.get("ready").isMember("rabbit")).as("rabbit in the group ready").isFalse();
        assertThat(health.healthForPath("rabbit")).as("rabbit in the general health").isNotNull();
    }

    @Test
    void theProbesAnswerWithoutAToken() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void theApiAsksForAToken() throws Exception {
        mvc.perform(get("/api/v1/traceability/units")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/traceability/units")).andExpect(status().isUnauthorized());
    }

    @Test
    void whatIsNotListedIsDeniedToEverybody() throws Exception {
        // Denied before it is looked up: 403, not 404, even to an administrator.
        mvc.perform(get("/api/v1/nothing").with(as("administrator"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/traceability/units").with(as("administrator"))).andExpect(status().isForbidden());
    }

    @Test
    void theContractIsServedWithItsTitleAndTheKeycloakScheme() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("ms-traceability API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }
}
