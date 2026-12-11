package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.coldchain.domain.Reading;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * {@code fridge_last_reading} is written in the transaction that stores the readings and never goes back in time
 * (YAW-244): the dashboard reads one row per fridge instead of probing the hypertable.
 */
class FridgeLastReadingIT extends AbstractDashboardIT {

    private static final Instant BASE = Instant.parse("2026-12-01T10:00:00Z");

    private Optional<Instant> lastOf(UUID fridge) {
        return jdbc.sql("SELECT ts FROM fridge_last_reading WHERE fridge_id = ?").param(fridge)
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).optional();
    }

    private double temperatureOf(UUID fridge) {
        return jdbc.sql("SELECT temperature FROM fridge_last_reading WHERE fridge_id = ?").param(fridge)
                .query(Double.class).single();
    }

    @Test
    void theNewestOfABatchWinsPerFridgeAndAnOlderReadingNeverMovesItBack() throws Exception {
        UUID a = fridge();
        UUID b = fridge();

        readingStore.insertNew(List.of(new Reading(a, BASE.plusSeconds(10), 4.0), new Reading(a, BASE.plusSeconds(30), 5.0),
                new Reading(a, BASE.plusSeconds(20), 4.5), new Reading(b, BASE.plusSeconds(5), 3.0)));
        assertThat(lastOf(a)).contains(BASE.plusSeconds(30));
        assertThat(temperatureOf(a)).isEqualTo(5.0);
        assertThat(lastOf(b)).contains(BASE.plusSeconds(5));

        // A late reading (a replay, an out-of-order delivery) is stored but is not the last one.
        readingStore.insertNew(List.of(new Reading(a, BASE.plusSeconds(1), 9.0)));
        assertThat(lastOf(a)).contains(BASE.plusSeconds(30));
        assertThat(temperatureOf(a)).isEqualTo(5.0);
        readingStore.insertNew(List.of(new Reading(a, BASE.plusSeconds(60), 6.0)));
        assertThat(lastOf(a)).contains(BASE.plusSeconds(60));
        // The same reading again changes nothing.
        readingStore.insertNew(List.of(new Reading(a, BASE.plusSeconds(60), 6.0)));
        assertThat(temperatureOf(a)).isEqualTo(6.0);
        assertThat(jdbc.sql("SELECT count(*) FROM fridge_last_reading WHERE fridge_id = ?").param(a).query(Long.class)
                .single()).isEqualTo(1);
    }

    @Test
    void aSensorThatIsNotAFridgeHasNoRow() {
        UUID unknown = UUID.randomUUID();

        readingStore.insertNew(List.of(new Reading(unknown, BASE, 4.0)));

        assertThat(readings(unknown)).isEqualTo(1);
        assertThat(lastOf(unknown)).isEmpty();
    }

    @Test
    void parallelWritersInAnyOrderEndWithTheNewestReading() throws Exception {
        UUID fridge = fridge();
        List<Reading> readings = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            readings.add(new Reading(fridge, BASE.plus(i, ChronoUnit.SECONDS), i));
        }
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                List<Reading> shuffled = new ArrayList<>(readings);
                Collections.shuffle(shuffled);
                done.add(pool.submit(() -> {
                    for (int i = 0; i < shuffled.size(); i += 5) {
                        readingStore.insertNew(shuffled.subList(i, Math.min(i + 5, shuffled.size())));
                    }
                }));
            }
            for (Future<?> f : done) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(readings(fridge)).isEqualTo(200);
        assertThat(lastOf(fridge)).contains(BASE.plusSeconds(199));
        assertThat(temperatureOf(fridge)).isEqualTo(199.0);
    }

    @Test
    void aReadingThatArrivesOverMqttBecomesTheLastReading() throws Exception {
        UUID fridge = dashFridge("mqtt");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        publish(fridge, payload(now.minusSeconds(2), 3.5));
        awaitReadings(fridge, 1);

        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(lastOf(fridge)).contains(now.minusSeconds(2)));
        fridgeAs(fridge, "logistics").andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.status").value("IN_RANGE"));
    }

    @Test
    void theMigrationBackfillRebuildsEveryRowFromTheHypertable() throws Exception {
        UUID fridge = fridge();
        seed(fridge, BASE, 4.0);
        seed(fridge, BASE.plusSeconds(90), 5.5);
        UUID neverReported = fridge();
        String migration = new String(getClass().getResourceAsStream("/db/migration/V5__fridge_last_reading.sql")
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        int from = migration.indexOf("INSERT INTO fridge_last_reading");
        String backfill = migration.substring(from, migration.indexOf(';', from));
        jdbc.sql("DELETE FROM fridge_last_reading").update();

        jdbc.sql(backfill).update();

        assertThat(lastOf(fridge)).contains(BASE.plusSeconds(90));
        assertThat(temperatureOf(fridge)).isEqualTo(5.5);
        assertThat(lastOf(neverReported)).isEmpty();
    }
}
