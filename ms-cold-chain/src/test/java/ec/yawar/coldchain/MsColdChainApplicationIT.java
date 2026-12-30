package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.PlatformScheduler;
import ec.yawar.platform.tracing.CorrelationIdFilter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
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
import org.testcontainers.utility.DockerImageName;

/**
 * The skeleton boots against real TimescaleDB (PostgreSQL 16) and RabbitMQ 4.2: Flyway builds the hypertable, the
 * continuous aggregate and the platform tables, the probes answer and the security matrix holds.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Testcontainers
class MsColdChainApplicationIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer TIMESCALE = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.3-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("coldchain_db");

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
    @Autowired HealthEndpoint health;
    @Autowired HealthEndpointGroups healthGroups;

    @Test
    void flywayCreatesTheSchemaAndThePlatformTables() {
        List<String> tables = jdbc.sql("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name
                """).query(String.class).list();

        assertThat(tables).contains("fridge", "reading", "excursion", "outbox", "inbox", "flyway_schema_history");
    }

    @Test
    void readingIsAHypertableWithDailyChunksAndCompression() {
        Map<String, Object> hypertable = jdbc.sql("""
                SELECT h.compression_enabled AS compressed,
                       (SELECT d.time_interval = INTERVAL '1 day' FROM timescaledb_information.dimensions d
                         WHERE d.hypertable_name = h.hypertable_name AND d.column_name = 'ts') AS chunk_interval
                FROM timescaledb_information.hypertables h
                WHERE h.hypertable_schema = 'public' AND h.hypertable_name = 'reading'
                """).query().singleRow();
        String compressionAfter = jdbc.sql("""
                SELECT config ->> 'compress_after' FROM timescaledb_information.jobs
                WHERE hypertable_name = 'reading' AND proc_name = 'policy_compression'
                """).query(String.class).single();

        assertThat(hypertable).containsEntry("compressed", true);
        assertThat(hypertable).containsEntry("chunk_interval", true);
        assertThat(compressionAfter).isEqualTo("7 days");
    }

    @Test
    void reading5minIsAContinuousAggregateWithARefreshPolicy() {
        Long aggregates = jdbc.sql("""
                SELECT count(*) FROM timescaledb_information.continuous_aggregates
                WHERE view_name = 'reading_5min' AND hypertable_name = 'reading'
                """).query(Long.class).single();
        Long policies = jdbc.sql("""
                SELECT count(*) FROM timescaledb_information.jobs
                WHERE proc_name = 'policy_refresh_continuous_aggregate' AND hypertable_name = 'reading_5min'
                """).query(Long.class).single();

        assertThat(aggregates).isEqualTo(1);
        assertThat(policies).isEqualTo(1);
    }

    @Test
    void duplicateReadingsAreAbsorbedByTheKeyAndTheAggregateSeesThem() {
        UUID sensor = UUID.randomUUID();
        String insert = "INSERT INTO reading (sensor_id, ts, temperature) "
                + "VALUES (?, now() - interval '30 minutes', ?) ON CONFLICT DO NOTHING";
        String first = "INSERT INTO reading (sensor_id, ts, temperature) "
                + "VALUES (?, timestamptz '2026-12-01 10:00:00+00', ?) ON CONFLICT DO NOTHING";

        assertThat(jdbc.sql(first).params(sensor, 4.0).update()).isEqualTo(1);
        // Same (sensor, ts) again, as after an MQTT redelivery or a Kafka replay: no error, no second row.
        assertThat(jdbc.sql(first).params(sensor, 4.0).update()).isZero();
        assertThat(jdbc.sql(insert).params(sensor, 6.0).update()).isEqualTo(1);

        jdbc.sql("CALL refresh_continuous_aggregate('reading_5min', NULL, NULL)").update();
        Map<String, Object> bucket = jdbc.sql("SELECT min_temperature, max_temperature, avg_temperature "
                + "FROM reading_5min WHERE sensor_id = ? AND bucket = timestamptz '2026-12-01 10:00:00+00'")
                .params(sensor).query().singleRow();
        assertThat(bucket).containsEntry("min_temperature", 4.0).containsEntry("max_temperature", 4.0);
    }

    @Test
    void onlyOneOpenExcursionPerFridge() {
        UUID fridge = UUID.randomUUID();
        jdbc.sql("INSERT INTO fridge (id, label, location_id, component, temp_min, temp_max) "
                + "VALUES (?, 'it fridge', ?, 'PLASMA', -40, -18)")
                .params(fridge, UUID.randomUUID()).update();
        String open = "INSERT INTO excursion (id, fridge_id, started_at, status) VALUES (?, ?, now(), 'OPEN')";
        jdbc.sql(open).params(UUID.randomUUID(), fridge).update();

        assertThatThrownBy(() -> jdbc.sql(open).params(UUID.randomUUID(), fridge).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void statementAndLockTimeoutsApplyToEveryConnection() {
        Map<String, Object> row = jdbc.sql("SELECT current_setting('statement_timeout') AS st, "
                + "current_setting('lock_timeout') AS lt").query().singleRow();

        assertThat(row).containsEntry("st", "5s").containsEntry("lt", "2s");
    }

    /** RabbitMQ down delays the events, it does not stop the API (ADR-048); the general health still reports it. */
    @Test
    void theDatabaseDecidesWhetherItIsReadyAndTheBrokerDoesNot() {
        assertThat(healthGroups.get("ready").isMember("db")).as("db in the group ready").isTrue();
        assertThat(healthGroups.get("ready").isMember("rabbit")).as("rabbit in the group ready").isFalse();
        assertThat(health.healthForPath("rabbit")).as("rabbit in the general health").isNotNull();
    }

    @Test
    void probesAreUp() throws Exception {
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
                .andExpect(jsonPath("$.info.title").value("ms-cold-chain API"))
                .andExpect(jsonPath("$.components.securitySchemes.keycloak.scheme").value("bearer"));
    }

    @Test
    void fridgesAreForLogisticsOnly() throws Exception {
        mvc.perform(get("/api/v1/fridges")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/fridges").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_donor"))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/fridges").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_hospital"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/fridges").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_logistics"))))
                .andExpect(status().isOk());
    }

    @Test
    void unknownPathsAreDeniedEvenWithAToken() throws Exception {
        mvc.perform(get("/actuator/env").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_logistics"))))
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
