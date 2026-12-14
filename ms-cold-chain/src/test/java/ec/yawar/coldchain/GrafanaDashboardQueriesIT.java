package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The SQL of the Grafana dashboard of the cold chain (YAW-244, ADR-049) runs against the real schema as the read-only role
 * that the data source uses: every panel query is valid, the key panels return the seeded data, and the role can read
 * nothing else and write nothing. Grafana macros are expanded here the way its PostgreSQL data source does.
 */
class GrafanaDashboardQueriesIT extends AbstractDashboardIT {

    private static final Path DASHBOARD = Path.of("..", "deploy", "grafana", "coldchain", "dashboards", "coldchain.json")
            .toAbsolutePath().normalize();
    private static final Path READER_SCRIPT = Path.of("..", "deploy", "local", "timescaledb", "grafana-reader.sh")
            .toAbsolutePath().normalize();
    private static final String READER_PASSWORD = "reader-test-" + UUID.randomUUID();

    private static boolean readerReady;

    /**
     * Runs the script once the schema exists: a {@code @BeforeAll} would run before Spring starts the context and Flyway,
     * and the grants name the tables, so the class passed only when another IT had migrated the shared database first.
     * (The password is on the command line of a throwaway exec in a throwaway container; the script itself never takes it
     * from a command line.)
     */
    @BeforeEach
    void createReaderRole() throws Exception {
        if (readerReady) {
            return;
        }
        TIMESCALE.copyFileToContainer(MountableFile.forHostPath(READER_SCRIPT), "/tmp/grafana-reader.sh");
        ExecResult run = TIMESCALE.execInContainer("sh", "-c",
                "GRAFANA_DB_PASSWORD='" + READER_PASSWORD + "' PGUSER=" + TIMESCALE.getUsername()
                        + " PGPASSWORD=" + TIMESCALE.getPassword() + " PGHOST=localhost PGDATABASE="
                        + TIMESCALE.getDatabaseName() + " sh /tmp/grafana-reader.sh");
        assertThat(run.getExitCode()).as(run.getStderr()).isZero();
        // The role is created once; running the script again (an upgrade of the chart) must work too.
        assertThat(TIMESCALE.execInContainer("sh", "-c",
                "GRAFANA_DB_PASSWORD='" + READER_PASSWORD + "' PGUSER=" + TIMESCALE.getUsername()
                        + " PGPASSWORD=" + TIMESCALE.getPassword() + " PGHOST=localhost PGDATABASE="
                        + TIMESCALE.getDatabaseName() + " sh /tmp/grafana-reader.sh").getExitCode()).isZero();
        readerReady = true;
    }

    private static Connection reader() throws SQLException {
        return DriverManager.getConnection(TIMESCALE.getJdbcUrl(), "grafana_reader", READER_PASSWORD);
    }

    /** What Grafana does to the query text before it reaches the database (time range: the last hour). */
    private static String expand(String sql, List<UUID> fridges, long intervalMs) {
        String ids = String.join(",", fridges.stream().map(i -> "'" + i + "'").toList());
        Instant now = Instant.now();
        return sql
                .replace("$__interval_ms", Long.toString(intervalMs))
                .replace("$__timeFrom()", "'" + now.minusSeconds(3600) + "'")
                .replace("$__timeTo()", "'" + now + "'")
                .replaceAll("\\$__timeGroupAlias\\(([^,]+),\\s*\\$__interval\\)", "time_bucket('1 minute', $1) AS \"time\"")
                .replaceAll("\\$__timeFilter\\(([^)]+)\\)", "$1 BETWEEN now() - interval '1 hour' AND now()")
                .replace("${fridge}", ids).replace("$fridge", ids)
                .replace("${stale_seconds}", "60").replace("$stale_seconds", "60");
    }

    private static List<String> sqlPanels() throws Exception {
        JsonNode dashboard = new ObjectMapper().readTree(Files.readString(DASHBOARD));
        List<String> queries = new ArrayList<>();
        for (JsonNode panel : dashboard.get("panels")) {
            for (JsonNode target : panel.path("targets")) {
                if (target.has("rawSql")) {
                    queries.add(panel.get("id").asInt() + "|" + target.get("rawSql").asString());
                }
            }
        }
        return queries;
    }

    private static List<List<String>> run(Connection c, String sql) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            int n = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= n; i++) {
                    row.add(String.valueOf(rs.getObject(i)));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    @Test
    void everySqlPanelRunsAsTheReadOnlyRoleAndReturnsTheSeededData() throws Exception {
        UUID inRange = dashFridge("gf-ok");
        UUID warm = dashFridge("gf-warm");
        Instant now = Instant.now();
        for (int s = 280; s >= 10; s -= 30) {
            report(inRange, now.minusSeconds(s), 4.0);
        }
        for (int s : new int[] {100, 70, 40, 10}) {
            report(warm, now.minusSeconds(s), 8.5);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM excursion WHERE fridge_id = ? AND status = 'OPEN'").param(warm)
                .query(Long.class).single()).as("the warm fridge has an open excursion").isEqualTo(1L);
        try (Connection admin = DriverManager.getConnection(TIMESCALE.getJdbcUrl(), TIMESCALE.getUsername(),
                TIMESCALE.getPassword()); Statement st = admin.createStatement()) {
            st.execute("CALL refresh_continuous_aggregate('reading_5min', NULL, NULL)");
        }

        List<UUID> both = List.of(inRange, warm);
        int executed = 0;
        try (Connection c = reader()) {
            for (String entry : sqlPanels()) {
                int panel = Integer.parseInt(entry.substring(0, entry.indexOf('|')));
                String sql = entry.substring(entry.indexOf('|') + 1);
                List<List<String>> rows = run(c, expand(sql, both, 60_000));
                executed++;
                if (sql.contains("$__interval_ms")) {
                    // The same query at an interval of 10 minutes takes its data from the continuous aggregate.
                    assertThat(run(c, expand(sql, both, 600_000))).as("panel %d at a 10-minute interval", panel)
                            .isNotEmpty();
                }
                switch (panel) {
                    case 5 -> assertThat(rows.stream().flatMap(List::stream).filter(v -> v.contains("gf-")).count())
                            .as("the status table lists both seeded fridges").isGreaterThanOrEqualTo(2);
                    case 6 -> assertThat(rows.stream().flatMap(List::stream).anyMatch(v -> v.contains("gf-warm")))
                            .as("the open excursion is listed").isTrue();
                    case 7 -> assertThat(rows).as("temperature or range of the selected fridges").isNotEmpty();
                    case 8 -> assertThat(rows).as("the excursion of the warm fridge, per day").isNotEmpty();
                    case 9 -> assertThat(rows).as("the 5-minute aggregate after a refresh").isNotEmpty();
                    default -> { /* valid and executable is what the other panels need */ }
                }
            }
        }
        assertThat(executed).as("every SQL target of the dashboard ran").isEqualTo(11);
    }

    /**
     * With no fridge registered (or none selected) the variable expands to nothing: the queries that take the selection
     * must still be valid SQL and return no rows, not fail with a syntax error as {@code IN ()} does.
     */
    /**
     * The password travels inside ALTER ROLE: if the session cannot turn the statement logging off (a role that is not a
     * superuser), the script must stop before sending it, not just warn.
     */
    @Test
    void theScriptRefusesToRunWhenTheLoggingGuardCannotBeSet() throws Exception {
        ExecResult run = TIMESCALE.execInContainer("sh", "-c",
                "GRAFANA_DB_PASSWORD='another-password' PGUSER=grafana_reader PGPASSWORD=" + READER_PASSWORD
                        + " PGHOST=localhost PGDATABASE=" + TIMESCALE.getDatabaseName() + " sh /tmp/grafana-reader.sh");

        assertThat(run.getExitCode()).as(run.getStdout() + run.getStderr()).isNotZero();
        assertThat(run.getStdout() + run.getStderr()).contains("refusing to run it");
        // The password was not changed: the role still opens a session with the one of the first run.
        reader().close();
    }

    @Test
    void theQueriesThatTakeTheFridgeSelectionAreValidSqlWhenItIsEmpty() throws Exception {
        int withSelection = 0;
        try (Connection c = reader()) {
            for (String entry : sqlPanels()) {
                int panel = Integer.parseInt(entry.substring(0, entry.indexOf('|')));
                String sql = entry.substring(entry.indexOf('|') + 1);
                if (!sql.contains("$fridge")) {
                    continue;
                }
                withSelection++;
                for (long intervalMs : new long[] {60_000, 600_000}) {
                    assertThat(run(c, expand(sql, List.of(), intervalMs))).as("panel %d with no fridge at %d ms", panel,
                            intervalMs).isEmpty();
                }
            }
        }
        assertThat(withSelection).as("the SQL targets that use the fridge selection (the temperature panel: three, the aggregate: one)")
                .isEqualTo(4);
    }

    @Test
    void theReadOnlyRoleCanReadItsTablesAndNothingElse() throws Exception {
        try (Connection c = reader()) {
            for (String table : List.of("fridge", "fridge_last_reading", "excursion", "reading", "reading_5min")) {
                run(c, "SELECT count(*) FROM " + table);
            }
            assertThatThrownBy(() -> run(c, "SELECT count(*) FROM outbox")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> run(c, "SELECT count(*) FROM inbox")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> run(c, "SELECT count(*) FROM flyway_schema_history"))
                    .hasMessageContaining("permission denied");
            // The statement exists before each lambda, so only execute() can be what throws.
            try (Statement st = c.createStatement()) {
                assertThatThrownBy(() -> st.execute("DELETE FROM fridge")).hasMessageContaining("read-only transaction");
                assertThatThrownBy(() -> st.execute("CREATE TABLE gf_x (a int)")).isInstanceOf(SQLException.class);
            }
        }
        // Even with the session flipped to writable, the role has no privilege to write.
        try (Connection c = reader(); Statement st = c.createStatement()) {
            st.execute("SET default_transaction_read_only = off");
            assertThatThrownBy(() -> st.execute("DELETE FROM fridge")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> st.execute("UPDATE excursion SET status = 'CLOSED'"))
                    .hasMessageContaining("permission denied");
            // No CREATE privilege either: the role owns nothing and cannot add a table, a view or a function.
            assertThatThrownBy(() -> st.execute("CREATE TABLE gf_writable (a int)"))
                    .hasMessageContaining("permission denied for schema public");
            assertThatThrownBy(() -> st.execute("CREATE VIEW gf_view AS SELECT 1"))
                    .hasMessageContaining("permission denied for schema public");
            assertThat(run(st.getConnection(), "SELECT has_schema_privilege('grafana_reader', 'public', 'CREATE')"))
                    .containsExactly(List.of("false"));
        }
    }
}
