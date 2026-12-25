package ec.yawar.analytics.infrastructure.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.archive.ArchiveException;
import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchiveStore;
import ec.yawar.analytics.application.archive.ArchivedMonth;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The monthly archive on real ClickHouse, which writes and reads the Parquet files itself, with the folder as the
 * store. Now is Saturday 4 March 2090: February has ended.
 */
class EventArchiveIT extends AbstractAnalyticsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final YearMonth FEBRUARY = YearMonth.of(2090, 2);
    private static final String FILE = "events-2090-02.parquet";
    private static final Path FOLDER = Path.of(System.getProperty("java.io.tmpdir"), "yawar-analytics-it-archive");

    @Autowired ArchiveService archive;
    @Autowired ArchiveStore store;

    @BeforeEach
    void nothingArchivedAndNoHistory() throws IOException {
        History.clear(clickHouse);
        if (Files.isDirectory(FOLDER)) {
            try (Stream<Path> files = Files.list(FOLDER)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Files.delete(file);
                }
            }
        }
    }

    private static ObjectNode row(String id, String type, String occurredAt, String payload, String storedAt) {
        ObjectNode row = JSON.createObjectNode();
        row.put("event_id", id);
        row.put("event_type", type);
        row.put("producer", "ms-" + type.substring(0, type.indexOf('.')));
        row.put("aggregate_id", "aggregate-of-" + id.substring(0, 8));
        row.put("aggregate_version", 7);
        row.put("occurred_at", occurredAt);
        row.put("schema_version", 2);
        row.put("correlation_id", "corr-" + id.substring(0, 8));
        row.put("known", !type.startsWith("coldchain"));
        row.put("payload", payload);
        row.put("stored_at", storedAt);
        return row;
    }

    /** Five events of February (one of them written twice), one of January and two of March. */
    private void threeMonthsOfHistory() {
        List<ObjectNode> rows = new ArrayList<>();
        rows.add(row("00000000-0000-4000-8000-000000000001", "appointments.donation.recorded",
                "2090-02-01T00:00:00.000Z", "{\"pointId\":\"p1\"}", "2090-02-01T00:00:01.123Z"));
        rows.add(row("ffffffff-ffff-4fff-bfff-ffffffffffff", "appointments.donation.recorded",
                "2090-02-28T23:59:59.999Z", "{\"note\":\"niño, \\\"año\\\" y\\nsalto\"}", "2090-03-01T00:00:00.001Z"));
        rows.add(row("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", "inventory.unit.available",
                "2090-02-14T12:30:00.500Z", "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\"}",
                "2090-02-14T12:30:01.000Z"));
        rows.add(row("11111111-2222-4333-8444-555555555555", "coldchain.excursion.started",
                "2090-02-14T12:30:00.500Z", "", "2090-02-14T12:31:00.000Z"));
        rows.add(row("99999999-8888-4777-a666-555555555555", "inventory.unit.available",
                "2090-02-20T08:00:00.000Z", "{}", "2090-02-20T08:00:00.250Z"));
        rows.add(row("aaaaaaaa-0000-4000-8000-000000000001", "appointments.donation.recorded",
                "2090-01-31T23:59:59.999Z", "{}", "2090-02-01T00:00:00.000Z"));
        rows.add(row("bbbbbbbb-0000-4000-8000-000000000001", "appointments.donation.recorded",
                "2090-03-01T00:00:00.000Z", "{}", "2090-03-01T00:00:00.100Z"));
        rows.add(row("bbbbbbbb-0000-4000-8000-000000000002", "inventory.unit.available",
                "2090-03-03T00:00:00.000Z", "{}", "2090-03-03T00:00:00.100Z"));
        clickHouse.insert("events", rows);
        // The same event delivered again a minute later: the history keeps the last one written.
        clickHouse.insert("events", List.of(row("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", "inventory.unit.available",
                "2090-02-14T12:30:00.500Z", "{\"bloodType\":\"O_NEG\",\"component\":\"RBC\"}",
                "2090-02-14T12:31:01.000Z")));
    }

    /** How many events of the month, a hash of every column of all of them, and how many of each type. */
    private String february() {
        String where = "FROM events FINAL WHERE toYYYYMM(occurred_at) = 209002";
        return clickHouse.query("""
                SELECT count() AS events, toString(sum(cityHash64(toString(event_id), event_type, producer,
                       aggregate_id, aggregate_version, toUnixTimestamp64Milli(occurred_at), schema_version,
                       correlation_id, known, payload, toUnixTimestamp64Milli(stored_at)))) AS hash
                """ + where, Map.of()).toString()
                + clickHouse.query("SELECT event_type, count() AS events " + where
                        + " GROUP BY event_type ORDER BY event_type", Map.of());
    }

    private long count(String sql) {
        return clickHouse.query("SELECT count() AS events FROM events " + sql, Map.of()).getFirst().get("events")
                .asLong();
    }

    @Test
    void aMonthIsArchivedLostRestoredAndIsThereAgainAsItWas() throws IOException {
        threeMonthsOfHistory();
        String before = february();
        assertThat(before).as("the month to archive").startsWith("[{\"events\":5,");

        ArchivedMonth archived = archive.archive(FEBRUARY);

        assertThat(archived).isEqualTo(new ArchivedMonth(FEBRUARY, FILE, 5));
        assertThat(store.exists(FILE)).isTrue();
        byte[] file = Files.readAllBytes(FOLDER.resolve(FILE));
        assertThat(new String(file, 0, 4, StandardCharsets.ISO_8859_1)).as("a Parquet file starts with its mark")
                .isEqualTo("PAR1");
        assertThat(new String(Arrays.copyOfRange(file, file.length - 4, file.length), StandardCharsets.ISO_8859_1))
                .as("and ends with it").isEqualTo("PAR1");
        assertThat(february()).as("archiving removes nothing").isEqualTo(before);

        History.clear(clickHouse);
        assertThat(count("")).as("the history was lost").isZero();

        ArchivedMonth restored = archive.restore(FEBRUARY);

        assertThat(restored).isEqualTo(new ArchivedMonth(FEBRUARY, FILE, 5));
        assertThat(february()).as("the same events, column by column").isEqualTo(before);
        assertThat(count("")).as("each event is once in the file, and only those of February").isEqualTo(5);
    }

    @Test
    void restoringAMonthThatIsStillThereOrTwiceChangesNothing() {
        threeMonthsOfHistory();
        String before = february();
        long everyMonth = count("FINAL");
        archive.archive(FEBRUARY);

        ArchivedMonth once = archive.restore(FEBRUARY);
        ArchivedMonth twice = archive.restore(FEBRUARY);

        assertThat(once.events()).isEqualTo(5);
        assertThat(twice.events()).isEqualTo(5);
        assertThat(february()).isEqualTo(before);
        assertThat(count("FINAL")).as("the other months are as they were").isEqualTo(everyMonth).isEqualTo(8);
    }

    @Test
    void onlyAMonthThatEndedAndHasEventsGetsAFile() {
        threeMonthsOfHistory();

        ArchiveException march = catchThrowableOfType(ArchiveException.class,
                () -> archive.archive(YearMonth.of(2090, 3)));
        ArchivedMonth december = archive.archive(YearMonth.of(2089, 12));
        ArchivedMonth january = archive.archive(YearMonth.of(2090, 1));

        assertThat(march).as("March has not ended").isNotNull();
        assertThat(march.reason()).isEqualTo(ArchiveException.Reason.MONTH_NOT_OVER);
        assertThat(december).isEqualTo(new ArchivedMonth(YearMonth.of(2089, 12), "events-2089-12.parquet", 0));
        assertThat(january).isEqualTo(new ArchivedMonth(YearMonth.of(2090, 1), "events-2090-01.parquet", 1));
        assertThat(store.exists("events-2090-03.parquet")).isFalse();
        assertThat(store.exists("events-2089-12.parquet")).isFalse();
        assertThat(store.exists("events-2090-01.parquet")).isTrue();
    }

    @Test
    void theMonthThatEndedIsArchivedOnceAndAMonthNeverArchivedCannotBeRestored() {
        threeMonthsOfHistory();

        assertThat(archive.archiveLastMonthOnce()).contains(new ArchivedMonth(FEBRUARY, FILE, 5));
        assertThat(archive.archiveLastMonthOnce()).isEmpty();

        ArchiveException missing = catchThrowableOfType(ArchiveException.class,
                () -> archive.restore(YearMonth.of(2090, 1)));
        assertThat(missing).isNotNull();
        assertThat(missing.reason()).isEqualTo(ArchiveException.Reason.NOT_ARCHIVED);
    }

    @Test
    void withoutClickHouseNothingIsArchivedAndItSaysSo() {
        threeMonthsOfHistory();
        LINE.cut();
        try {
            AnalyticsUnavailableException down = catchThrowableOfType(AnalyticsUnavailableException.class,
                    () -> archive.archive(FEBRUARY));

            assertThat(down).isNotNull();
            assertThat(store.exists(FILE)).isFalse();
        } finally {
            LINE.restore();
        }
    }
}
