package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.PlatformScheduler;
import ec.yawar.platform.tracing.CorrelationIdFilter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** The skeleton boots against real PostgreSQL 16 and RabbitMQ 4.2: platform tables, probes, contract, security. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Testcontainers
class MsAppointmentsApplicationIT {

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
    @Autowired Outbox outbox;
    @Autowired ConsumerSupport consumerSupport;
    @Autowired PlatformScheduler scheduler;
    @Autowired CorrelationIdFilter correlationIdFilter;

    @Test
    void flywayCreatesThePlatformTables() {
        List<String> tables = jdbc.sql("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name
                """).query(String.class).list();

        assertThat(tables).contains("outbox", "inbox", "flyway_schema_history");
    }

    @Test
    void statementAndLockTimeoutsApplyToEveryConnection() {
        Map<String, Object> row = jdbc.sql("SELECT current_setting('statement_timeout') AS st, "
                + "current_setting('lock_timeout') AS lt").query().singleRow();

        assertThat(row).containsEntry("st", "5s").containsEntry("lt", "2s");
    }

    @Test
    void probesAreUpIncludingDatabaseAndBroker() throws Exception {
        mvc.perform(get("/health/live")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/health/ready")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void infoIsPublicForTheConfigRefreshDemo() throws Exception {
        mvc.perform(get("/info")).andExpect(status().isOk()).andExpect(jsonPath("$.yawar.environment").exists());
    }

    @Test
    void openApiContractIsPublished() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("ms-appointments API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }

    @Test
    void unknownPathsAreDeniedEvenWithAToken() throws Exception {
        mvc.perform(get("/api/v1/appointments/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/env").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_donor"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void responsesCarryACorrelationId() throws Exception {
        mvc.perform(get("/health/live").header("X-Correlation-Id", "req-1"))
                .andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getHeader("X-Correlation-Id")).isEqualTo("req-1"));
    }

    @Test
    void platformIsWiredIn() {
        assertThat(outbox).isNotNull();
        assertThat(consumerSupport.maxAttempts()).isEqualTo(5);
        assertThat(scheduler.isRunning()).isTrue();
        assertThat(correlationIdFilter).isNotNull();
    }
}
