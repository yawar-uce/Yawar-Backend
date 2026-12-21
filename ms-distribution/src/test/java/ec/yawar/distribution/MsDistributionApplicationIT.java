package ec.yawar.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The service starts against a real PostgreSQL and RabbitMQ: migrations, probes and the closed door. */
class MsDistributionApplicationIT extends AbstractDistributionIT {

    @Test
    void flywayCreatedTheTablesOfThePlatform() {
        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = current_schema()").query(String.class).list();

        assertThat(tables).contains("outbox", "inbox");
    }

    @Test
    void theProbesAnswerWithoutAToken() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void anUnknownPathInsideTheApiIsDenied() throws Exception {
        // Denied before it is looked up: everything that is not listed answers 403 to a signed-in caller.
        mvc.perform(get("/api/v1/nothing").with(logistics())).andExpect(status().isForbidden());
    }

    @Test
    void theContractIsServedWithItsTitleAndTheKeycloakScheme() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("ms-distribution API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }
}
