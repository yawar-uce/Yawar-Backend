package ec.yawar.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.platform.inbox.IdempotentInbox;
import ec.yawar.platform.outbox.Outbox;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The service starts against a real ClickHouse and RabbitMQ and nothing else: no DataSource, no PostgreSQL and none of
 * the tables of yawar-platform. The probes are open and every other door is closed.
 */
class MsAnalyticsApplicationIT extends AbstractAnalyticsIT {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");

    @Autowired ApplicationContext context;

    @Test
    void thereIsNoDataSourceAndNoOutboxOrInboxOfThePlatform() {
        assertThat(clickHouse.query("SELECT 1 AS one", Map.of())).as("ClickHouse answers").hasSize(1);
        assertThat(context.getBeanNamesForType(Outbox.class)).as("outbox beans").isEmpty();
        assertThat(context.getBeanNamesForType(IdempotentInbox.class)).as("inbox beans").isEmpty();
        assertThat(context.getBeanNamesForType(PlatformTransactionManager.class)).as("transaction managers").isEmpty();
        assertThat(context.getBeanDefinitionNames()).as("no bean is a DataSource")
                .noneMatch(name -> name.toLowerCase().contains("datasource"));
        // And the database has nothing of the platform: only what the service creates.
        assertThat(clickHouse.query("SELECT name FROM system.tables WHERE database = {db:String} "
                + "AND name IN ('outbox', 'inbox', 'flyway_schema_history')", Map.of("db", DATABASE))).isEmpty();
    }

    @Test
    void theServiceReachesClickHouseWithItsOwnAccount() {
        assertThat(clickHouse.query("SELECT currentUser() AS user, currentDatabase() AS db", Map.of()))
                .singleElement().satisfies(row -> {
                    assertThat(row.path("user").asString()).isEqualTo(USER);
                    assertThat(row.path("db").asString()).isEqualTo(DATABASE);
                });
    }

    /** The tests run on the ClickHouse of the local stack: 1 GiB and the settings of deploy/local/clickhouse. */
    @Test
    void clickHouseRunsWithTheSmallSettingsOfTheLocalStack() {
        assertThat(clickHouse.query("SELECT name, value FROM system.settings WHERE name IN ('max_threads', "
                + "'max_memory_usage') ORDER BY name", Map.of())).extracting(row -> row.path("value").asString())
                .containsExactly("402653184", "2");
        assertThat(clickHouse.query("SELECT value FROM system.server_settings WHERE name = 'mark_cache_size'",
                Map.of())).extracting(row -> row.path("value").asString()).containsExactly("67108864");
    }

    @Test
    void theProbesAnswerWithoutAToken() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void whatIsNotListedIsDeniedToEveryRole() throws Exception {
        for (String role : ALL_ROLES) {
            // Denied before it is looked up: everything that is not listed answers 403 to a signed-in caller.
            mvc.perform(get("/api/v1/nothing").with(role(role))).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/nothing").with(role(role))).andExpect(status().isForbidden());
            mvc.perform(get("/env").with(role(role))).andExpect(status().isForbidden());
        }
    }

    @Test
    void withoutATokenTheApiAnswers401() throws Exception {
        mvc.perform(get("/api/v1/nothing")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/analytics")).andExpect(status().isUnauthorized());
    }

    @Test
    void theContractIsServedWithItsTitleAndTheKeycloakScheme() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("ms-analytics API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }
}
