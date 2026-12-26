package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.demo.DemoDemand;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * The three methods over the three years of fictitious demand of the default seed. It measures and writes what comes
 * out ({@code target/forecast-demo-accuracy.txt}); no error is required to be small, and the generator is not tuned
 * for it.
 */
class DemoForecastAccuracyTest {

    private static final long SEED = 20260101L;
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");

    private final List<DemandSeries> series = DemandSeries.of(DemoDemand.generate(SEED, LAST_WEEK), LAST_WEEK);

    @Test
    void everySeriesOfTheDemoDataHasItsThreeYearsAndAForecast() {
        assertThat(series).hasSize(32);
        Map<ForecastMethod, Integer> chosen = new EnumMap<>(ForecastMethod.class);
        for (DemandSeries one : series) {
            assertThat(one.units()).as(one.bloodType() + " " + one.component()).hasSize(DemoDemand.WEEKS);
            SeriesForecast forecast = new Forecaster().forecast(one.history());

            assertThat(forecast.status()).isEqualTo(ForecastStatus.OK);
            assertThat(forecast.shortHistory()).isFalse();
            assertThat(forecast.weeksUsed()).isEqualTo(156);
            assertThat(forecast.backtestWeeks()).isEqualTo(8);
            assertThat(forecast.weeks()).hasSize(4).allSatisfy(week -> {
                assertThat(week.low()).isNotNegative();
                assertThat(week.demand()).isBetween(week.low(), week.high());
            });
            // Chosen without looking at the eight weeks that measure it: the same method when those do not exist.
            double[] before = Arrays.copyOf(one.history(), one.history().length - Forecaster.BACKTEST_WEEKS);
            assertThat(forecast.method()).as(one.bloodType() + " " + one.component())
                    .isEqualTo(bestOverTheLastWeeksOf(before));
            assertThat(forecast.accuracy()).isEqualTo(Backtest.run(Forecaster.strategy(forecast.method()),
                    one.history(), Forecaster.BACKTEST_WEEKS).accuracy());
            chosen.merge(forecast.method(), 1, Integer::sum);
        }
        assertThat(chosen.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(32);
    }

    private static ForecastMethod bestOverTheLastWeeksOf(double[] history) {
        ForecastMethod best = null;
        double least = Double.POSITIVE_INFINITY;
        for (ForecastMethod method : List.of(ForecastMethod.MOVING_AVERAGE, ForecastMethod.HOLT,
                ForecastMethod.HOLT_WINTERS)) {
            double error = Backtest.run(Forecaster.strategy(method), history, 8).accuracy().absoluteError();
            if (error < least) {
                best = method;
                least = error;
            }
        }
        return best;
    }

    @Test
    void theThreeMethodsAreMeasuredOverTheSameEightWeeksOfEverySeries() throws IOException {
        assertThat(series).hasSize(32);
        List<ForecastStrategy> strategies = List.of(new MovingAverage(), new Holt(), new HoltWinters());
        List<String> lines = new ArrayList<>();
        lines.add("Demo demand, seed " + SEED + ", 156 weeks up to " + LAST_WEEK + ", 32 series.");
        lines.add("Backtest: the last 8 weeks of every series, one week ahead, rolling origin (256 weeks).");
        lines.add(String.format(Locale.ROOT, "%-15s %8s %8s %8s %9s", "method", "WAPE", "MAPE", "skipped", "coverage"));
        for (ForecastStrategy strategy : strategies) {
            List<Backtest.Week> weeks = new ArrayList<>();
            for (DemandSeries one : series) {
                weeks.addAll(Backtest.run(strategy, one.history(), Forecaster.BACKTEST_WEEKS).weeks());
            }
            Accuracy all = Accuracy.of(weeks);

            assertThat(all.weeks()).as(strategy.method() + ": the same weeks for every method").isEqualTo(256);
            assertThat(all.wape()).isNotNull().isPositive().isFinite();
            assertThat(all.mape()).isNotNull().isPositive().isFinite();
            assertThat(all.mapeSkippedWeeks()).as("the rare series have weeks of zero demand").isPositive();
            assertThat(all.intervalCoverage()).isBetween(0.0, 1.0);
            lines.add(String.format(Locale.ROOT, "%-15s %8.4f %8.4f %8d %9.4f", strategy.method(), all.wape(),
                    all.mape(), all.mapeSkippedWeeks(), all.intervalCoverage()));
        }
        // What the service would answer: for each series, the method that did best in the eight weeks before these.
        List<Backtest.Week> ofChosen = new ArrayList<>();
        Map<String, List<Accuracy>> chosenByType = new TreeMap<>();
        Map<String, List<Accuracy>> baselineByType = new TreeMap<>();
        Map<ForecastMethod, Integer> chosen = new EnumMap<>(ForecastMethod.class);
        for (DemandSeries one : series) {
            ForecastMethod method = new Forecaster().forecast(one.history()).method();
            chosen.merge(method, 1, Integer::sum);
            ForecastStrategy strategy = strategies.stream().filter(each -> each.method() == method).findFirst()
                    .orElseThrow();
            Backtest.Result measured = Backtest.run(strategy, one.history(), Forecaster.BACKTEST_WEEKS);
            ofChosen.addAll(measured.weeks());
            chosenByType.computeIfAbsent(one.bloodType(), type -> new ArrayList<>()).add(measured.accuracy());
            baselineByType.computeIfAbsent(one.bloodType(), type -> new ArrayList<>()).add(Backtest
                    .run(strategies.getFirst(), one.history(), Forecaster.BACKTEST_WEEKS).accuracy());
        }
        Accuracy all = Accuracy.of(ofChosen);
        lines.add(String.format(Locale.ROOT, "%-15s %8.4f %8.4f %8d %9.4f", "chosen", all.wape(), all.mape(),
                all.mapeSkippedWeeks(), all.intervalCoverage()));
        lines.add("Series per chosen method: " + chosen);
        lines.add("By blood type (4 components, 32 weeks each): the chosen method and the moving average, same weeks.");
        lines.add(String.format(Locale.ROOT, "%-7s %7s %7s %9s %9s %9s %9s", "type", "units", "skipped", "WAPE",
                "WAPE avg", "MAPE", "MAPE avg"));
        for (String type : chosenByType.keySet()) {
            Accuracy mine = Accuracy.together(chosenByType.get(type));
            Accuracy average = Accuracy.together(baselineByType.get(type));
            assertThat(mine.weeks()).as(type).isEqualTo(average.weeks()).isEqualTo(32);
            assertThat(mine.demand()).isEqualTo(average.demand());
            lines.add(String.format(Locale.ROOT, "%-7s %7.0f %7d %9.4f %9.4f %9.4f %9.4f", type, mine.demand(),
                    mine.mapeSkippedWeeks(), mine.wape(), average.wape(), mine.mape(), average.mape()));
        }
        Files.createDirectories(Path.of("target"));
        Files.write(Path.of("target", "forecast-demo-accuracy.txt"), lines);
        lines.forEach(System.out::println);

        assertThat(all.weeks()).isEqualTo(256);
        assertThat(chosenByType).hasSize(8);
    }
}
