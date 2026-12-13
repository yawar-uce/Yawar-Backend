package ec.yawar.coldchain.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.coldchain.domain.Reading;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.awaitility.Awaitility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** The hypertable with the real migrations: the natural key is the arbiter of every insert. */
@Testcontainers
class JdbcReadingStoreIT {

    @Container
    static final PostgreSQLContainer TIMESCALE = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.3-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("coldchain_db");

    static JdbcTemplate jdbc;
    static JdbcReadingStore store;

    @BeforeAll
    static void migrate() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(TIMESCALE.getJdbcUrl(),
                TIMESCALE.getUsername(), TIMESCALE.getPassword());
        // The image restarts PostgreSQL after its init scripts: wait until the published port really accepts.
        Awaitility.await().atMost(Duration.ofSeconds(30)).ignoreExceptions().until(() -> {
            try (var connection = dataSource.getConnection()) {
                return connection.isValid(2);
            }
        });
        Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/yawar-platform", "classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        store = new JdbcReadingStore(jdbc);
    }

    private static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");

    private long rows(UUID fridge) {
        return jdbc.queryForObject("SELECT count(*) FROM reading WHERE sensor_id = ?", Long.class, fridge);
    }

    @Test
    void returnsOnlyTheReadingsThatWereNew() {
        UUID fridge = UUID.randomUUID();
        Reading a = new Reading(fridge, T0, 4.0);
        Reading b = new Reading(fridge, T0.plusSeconds(10), 4.5);

        assertThat(store.insertNew(List.of(a))).containsExactly(a);
        assertThat(store.insertNew(List.of(a, b))).containsExactly(b);
        assertThat(store.insertNew(List.of(a, b))).isEmpty();
        assertThat(rows(fridge)).isEqualTo(2);
    }

    @Test
    void duplicatesInsideOneBatchAreOneRow() {
        UUID fridge = UUID.randomUUID();
        Reading a = new Reading(fridge, T0, 4.0);

        assertThat(store.insertNew(List.of(a, a, new Reading(fridge, T0, 4.0)))).hasSize(1);
        assertThat(rows(fridge)).isEqualTo(1);
    }

    @Test
    void theFirstValueOfAKeyWinsAndAReplayNeverOverwritesIt() {
        UUID fridge = UUID.randomUUID();
        store.insertNew(List.of(new Reading(fridge, T0, 4.0)));

        store.insertNew(List.of(new Reading(fridge, T0, 9.9)));

        assertThat(jdbc.queryForObject("SELECT temperature FROM reading WHERE sensor_id = ?", Double.class, fridge))
                .isEqualTo(4.0);
    }

    @Test
    void keepsMicrosecondsAndStoresEveryFridgeOfABatch() {
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        Instant micros = Instant.parse("2026-12-11T10:00:00.123456Z");

        List<Reading> inserted = store.insertNew(List.of(new Reading(one, micros, -18.25),
                new Reading(two, micros, 2.0)));

        assertThat(inserted).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT ts FROM reading WHERE sensor_id = ?", java.sql.Timestamp.class, one)
                .toInstant()).isEqualTo(micros);
    }

    @Test
    void anEmptyBatchTouchesNothing() {
        assertThat(store.insertNew(List.of())).isEmpty();
        assertThat(store.registeredFridges(List.of())).isEmpty();
    }

    @Test
    void concurrentInsertsOfTheSameReadingsLeaveOneRowEach() throws Exception {
        UUID fridge = UUID.randomUUID();
        List<Reading> readings = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            readings.add(new Reading(fridge, T0.plusSeconds(i), 4.0));
        }
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Callable<Integer> insert = () -> store.insertNew(readings).size();
                results.add(pool.submit(insert));
            }
            int newInTotal = 0;
            for (Future<Integer> result : results) {
                newInTotal += result.get();
            }
            // Whoever won each row reported it; nobody reported it twice.
            assertThat(newInTotal).isEqualTo(50);
            assertThat(rows(fridge)).isEqualTo(50);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void registeredFridgesAreTheOnesInTheFridgeTable() {
        UUID known = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        jdbc.update("INSERT INTO fridge (id, label, location_id, component, temp_min, temp_max) "
                + "VALUES (?, 'store it', ?, 'PLASMA', -40, -18)", known, UUID.randomUUID());

        assertThat(store.registeredFridges(List.of(known, unknown))).isEqualTo(Set.of(known));
    }
}
