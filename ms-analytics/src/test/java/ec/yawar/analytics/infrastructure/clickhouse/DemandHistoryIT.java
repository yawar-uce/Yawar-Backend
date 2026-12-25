package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.application.forecast.DemandHistory;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.demo.DemoDemand;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The weekly demand of each dataset in real ClickHouse. Now is Saturday 4 March 2090: the week that is not over starts
 * on Monday 27 February, and the last whole one on 20 February.
 */
class DemandHistoryIT extends AbstractAnalyticsIT {

    private static final LocalDate THIS_WEEK = LocalDate.parse("2090-02-27");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");

    @Autowired DemandHistory history;
    @Autowired DemoDataService demoData;
    @Autowired IndicatorsReader indicators;

    @BeforeEach
    void nothingYet() {
        History.clear(clickHouse);
        clickHouse.execute("TRUNCATE TABLE demo_demand", Map.of());
    }

    private static History.Event demoRequest(String request, Instant at, int quantity) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", request);
        payload.put("hospitalCode", "H-01");
        payload.put("bloodType", "O_POS");
        payload.put("component", "RBC");
        payload.put("quantity", quantity);
        payload.put("priority", "NORMAL");
        payload.put("demo", true);
        return new History.Event("distribution.request.created", request, 1, at, payload);
    }

    @Test
    void theRealDemandIsTheUnitsOfTheRequestsPerWeekBloodTypeAndComponent() {
        History.write(clickHouse, NOW,
                History.requestCreated("r-1", Instant.parse("2090-02-07T15:00:00Z"), "O_POS", "RBC", 4),
                History.requestCreated("r-2", Instant.parse("2090-02-09T15:00:00Z"), "O_POS", "RBC", 6),
                History.requestCreated("r-3", Instant.parse("2090-02-09T16:00:00Z"), "A_NEG", "PLASMA", 2),
                History.requestCreated("r-4", Instant.parse("2090-02-21T15:00:00Z"), "O_POS", "RBC", 3));

        assertThat(history.weekly(Dataset.REAL, THIS_WEEK)).containsExactly(
                new WeeklyDemand(LocalDate.parse("2090-02-06"), "A_NEG", "PLASMA", 2),
                new WeeklyDemand(LocalDate.parse("2090-02-06"), "O_POS", "RBC", 10),
                new WeeklyDemand(LAST_WEEK, "O_POS", "RBC", 3));
    }

    @Test
    void theWeekIsTheOneOfTheNetworkAndTheOneThatIsNotOverIsLeftOut() {
        History.write(clickHouse, NOW,
                // 23:59:59 of Sunday 26 February in Guayaquil: still the week of the 20th.
                History.requestCreated("r-1", Instant.parse("2090-02-27T04:59:59Z"), "B_POS", "PLATELETS", 1),
                // Midnight of Monday 27: the week that is not over.
                History.requestCreated("r-2", Instant.parse("2090-02-27T05:00:00Z"), "B_POS", "PLATELETS", 50),
                History.requestCreated("r-3", Instant.parse("2090-03-03T15:00:00Z"), "B_POS", "PLATELETS", 70));

        assertThat(history.weekly(Dataset.REAL, THIS_WEEK))
                .containsExactly(new WeeklyDemand(LAST_WEEK, "B_POS", "PLATELETS", 1));
        assertThat(history.weekly(Dataset.REAL, LAST_WEEK)).isEmpty();
    }

    @Test
    void theDemoDemandIsExactlyWhatWasGeneratedAndNothingOfTheNetwork() {
        demoData.generate();
        History.write(clickHouse, NOW,
                History.requestCreated("r-1", Instant.parse("2090-02-21T15:00:00Z"), "O_POS", "RBC", 3));

        List<WeeklyDemand> demo = history.weekly(Dataset.DEMO, THIS_WEEK);

        assertThat(demo).hasSize(4992)
                .containsExactlyInAnyOrderElementsOf(DemoDemand.generate(20260101L, LAST_WEEK));
        assertThat(history.weekly(Dataset.DEMO, LAST_WEEK)).as("only the weeks before").hasSize(4992 - 32)
                .allSatisfy(week -> assertThat(week.weekStart()).isBefore(LAST_WEEK));
    }

    @Test
    void theRealDemandNeverHoldsAnythingFictitious() {
        demoData.generate();
        History.write(clickHouse, NOW,
                History.requestCreated("r-1", Instant.parse("2090-02-21T15:00:00Z"), "O_POS", "RBC", 3),
                demoRequest("r-demo", Instant.parse("2090-02-21T16:00:00Z"), 900));

        assertThat(history.weekly(Dataset.REAL, THIS_WEEK))
                .containsExactly(new WeeklyDemand(LAST_WEEK, "O_POS", "RBC", 3));
    }

    @Test
    void theDashboardOfTheDemoDatasetShowsTheFictitiousDemandWeekByWeek() {
        demoData.generate();
        History.write(clickHouse, NOW,
                History.requestCreated("r-1", Instant.parse("2090-02-21T15:00:00Z"), "O_POS", "RBC", 3));
        Map<LocalDate, Long> generated = DemoDemand.generate(20260101L, LAST_WEEK).stream()
                .collect(Collectors.groupingBy(WeeklyDemand::weekStart, Collectors.summingLong(WeeklyDemand::units)));
        // Wednesday 1 February to Tuesday 28: it touches the weeks of 30 January … 27 February.
        Period period = new Period(LocalDate.parse("2090-02-01"), LocalDate.parse("2090-02-28"));

        Dashboard.Demand demo = indicators.demand(Dataset.DEMO, period);

        assertThat(demo.byWeek()).extracting(Dashboard.WeekUnits::weekStart).containsExactly(
                LocalDate.parse("2090-01-30"), LocalDate.parse("2090-02-06"), LocalDate.parse("2090-02-13"),
                LAST_WEEK, THIS_WEEK);
        assertThat(demo.byWeek()).extracting(Dashboard.WeekUnits::units).containsExactly(
                generated.get(LocalDate.parse("2090-01-30")), generated.get(LocalDate.parse("2090-02-06")),
                generated.get(LocalDate.parse("2090-02-13")), generated.get(LAST_WEEK), 0L);
        assertThat(demo.units()).isGreaterThan(2000);
        assertThat(demo.requests()).as("no request is fictitious").isZero();
        assertThat(demo.delivered()).isZero();
        assertThat(demo.medianHoursToDelivery()).isNull();

        Dashboard.Demand real = indicators.demand(Dataset.REAL, period);
        assertThat(real.units()).as("and the real one shows only the requests").isEqualTo(3);
        assertThat(real.requests()).isEqualTo(1);
    }

    @Test
    void theDemoDatasetHasDataSinceItsFirstFictitiousWeekAndTheRealOneDoesNotMove() {
        assertThat(indicators.span(Dataset.DEMO)).isEqualTo(DataSpan.nothing());

        demoData.generate();

        // Midnight of Monday 3 March 2087 in Guayaquil; the newest is the run itself.
        assertThat(indicators.span(Dataset.DEMO)).isEqualTo(new DataSpan(Instant.parse("2087-03-03T05:00:00Z"), NOW));
        assertThat(indicators.span(Dataset.REAL)).isEqualTo(DataSpan.nothing());
    }
}
