package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.interfaces.cli.DemoDataCommand;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;

/** The fictitious demand in real ClickHouse. Now is Saturday 4 March 2090: the last whole week starts on 20 February. */
class DemoDataIT extends AbstractAnalyticsIT {

    @Autowired DemoDataService demoData;
    @Autowired ApplicationContext context;

    @BeforeEach
    void nothingYet() {
        History.clear(clickHouse);
        clickHouse.execute("TRUNCATE TABLE demo_demand", Map.of());
    }

    private JsonNode summary() {
        return clickHouse.query("""
                SELECT count() AS weeks, uniqExact(blood_type, component) AS series, uniqExact(week_start) AS mondays,
                       toString(min(week_start)) AS first, toString(max(week_start)) AS last, sum(units) AS total,
                       uniqExact(seed) AS seeds, toString(min(seed)) AS first_seed, uniqExact(generated_at) AS runs,
                       toString(sum(cityHash64(week_start, blood_type, component, units))) AS fingerprint
                FROM demo_demand FINAL
                """, Map.of()).getFirst();
    }

    @Test
    void theCommandWritesThreeYearsOfWeeksForThe32Series() {
        assertThat(demoData.generate()).isEqualTo(4992);

        JsonNode summary = summary();
        assertThat(summary.path("weeks").asLong()).isEqualTo(4992);
        assertThat(summary.path("series").asLong()).isEqualTo(32);
        assertThat(summary.path("mondays").asLong()).isEqualTo(156);
        assertThat(summary.path("first").asString()).isEqualTo("2087-03-03");
        assertThat(summary.path("last").asString()).isEqualTo("2090-02-20");
        assertThat(summary.path("total").asLong()).isBetween(90_000L, 120_000L);
        assertThat(summary.path("first_seed").asString()).isEqualTo("20260101");
        assertThat(summary.path("seeds").asLong()).isEqualTo(1);
    }

    @Test
    void generatingAgainLeavesTheSameFiguresAndNothingOfAnOlderRun() {
        demoData.generate();
        String fingerprint = summary().path("fingerprint").asString();
        // A week left by an older run, which the new one does not generate.
        clickHouse.execute("""
                INSERT INTO demo_demand (week_start, blood_type, component, units, seed, generated_at)
                VALUES ('2080-01-01', 'O_POS', 'RBC', 999, 1, now64(3))
                """, Map.of());
        moveClockTo(NOW.plusSeconds(3600));

        demoData.generate();

        JsonNode summary = summary();
        assertThat(summary.path("weeks").asLong()).isEqualTo(4992);
        assertThat(summary.path("fingerprint").asString()).isEqualTo(fingerprint).isNotEqualTo("0");
        assertThat(summary.path("first").asString()).isEqualTo("2087-03-03");
        assertThat(summary.path("runs").asLong()).as("only the rows of the last run are there").isEqualTo(1);
    }

    @Test
    void theFictitiousDemandNeverEntersTheHistoryOfTheNetwork() {
        demoData.generate();

        assertThat(clickHouse.query("SELECT count() AS n FROM events", Map.of()).getFirst().path("n").asLong()).isZero();
        assertThat(summary().path("weeks").asLong()).as("and it was generated").isEqualTo(4992);
    }

    @Test
    void aServiceThatStartedNormallyHasNoCommandAndGeneratedNothing() {
        assertThat(context.getBeansOfType(DemoDataCommand.class)).isEmpty();
        assertThat(summary().path("weeks").asLong()).isZero();
        assertThat(context.getBeansOfType(DemoDataService.class)).as("but the service can be asked to").hasSize(1);
    }
}
