package ec.yawar.analytics.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Forecaster;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrainingTest {

    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final double[] B1 = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38, 41};

    /** O positive red cells grow three units a week; A positive plasma is the series B1 of the reference. */
    private static List<DemandSeries> histories(int weeks, LocalDate lastWeek) {
        List<WeeklyDemand> rows = new ArrayList<>();
        for (int week = 0; week < weeks; week++) {
            LocalDate monday = lastWeek.minusWeeks(weeks - 1L - week);
            rows.add(new WeeklyDemand(monday, "O_POS", "RBC", 3L * week + 5));
            rows.add(new WeeklyDemand(monday, "A_POS", "PLASMA", (long) B1[week % B1.length]));
        }
        return DemandSeries.of(rows, lastWeek);
    }

    /** The model with one series forecast by another method. */
    private static TrainedModel with(TrainedModel model, List<DemandSeries> histories, String bloodType,
            String component, ForecastMethod method) {
        List<ModelSeries> series = new ArrayList<>();
        for (ModelSeries one : model.series()) {
            if (!one.is(bloodType, component)) {
                series.add(one);
                continue;
            }
            DemandSeries history = histories.stream()
                    .filter(each -> each.bloodType().equals(bloodType) && each.component().equals(component))
                    .findFirst().orElseThrow();
            series.add(new ModelSeries(bloodType, component, one.lastWeek(),
                    new Forecaster().forecast(history.history(), method), one.history()));
        }
        return new TrainedModel(model.firstWeek(), model.lastWeek(), model.weeksUsed(), model.backtestWeeks(),
                model.accuracy(), series);
    }

    @Test
    void trainingFitsThe32SeriesEachWithItsBestMethod() {
        TrainedModel model = Training.train(histories(20, LAST_WEEK), LAST_WEEK);

        assertThat(model.series()).hasSize(32);
        assertThat(model.hasData()).isTrue();
        assertThat(model.firstWeek()).isEqualTo(LAST_WEEK.minusWeeks(19));
        assertThat(model.lastWeek()).isEqualTo(LAST_WEEK);
        assertThat(model.weeksUsed()).isEqualTo(20);
        assertThat(model.backtestWeeks()).isEqualTo(8);
        assertThat(model.series("O_POS", "RBC").forecast().method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(model.series("O_POS", "RBC").forecast().parameters()).containsOnlyKeys("alpha", "beta");
        assertThat(model.series("O_POS", "RBC").lastWeek()).isEqualTo(LAST_WEEK);
        assertThat(model.series("A_POS", "PLASMA").forecast().method()).as("the best of the weeks before the last eight")
                .isEqualTo(ForecastMethod.HOLT);
        assertThat(model.series("AB_NEG", "RBC").forecast().method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(model.series("AB_NEG", "PLATELETS").forecast().status()).as("never asked for: zero, not unknown")
                .isEqualTo(ForecastStatus.OK);
        assertThat(model.series("AB_NEG", "PLATELETS").forecast().weeks().getFirst().demand()).isZero();
    }

    @Test
    void theErrorsOfTheModelAreThoseOfAllItsSeriesTogether() {
        TrainedModel model = Training.train(histories(20, LAST_WEEK), LAST_WEEK);

        assertThat(model.accuracy()).isNotNull();
        assertThat(model.accuracy().weeks()).isEqualTo(32 * 8);
        assertThat(model.accuracy().mapeSkippedWeeks()).as("30 series of zeros and two weeks of B1").isEqualTo(30 * 8 + 2);
        double absolute = model.series().stream().mapToDouble(one -> one.forecast().accuracy().absoluteError()).sum();
        assertThat(model.accuracy().absoluteError()).isEqualTo(absolute).isPositive();
        assertThat(model.accuracy().wape()).isEqualTo(absolute / model.accuracy().demand());
    }

    @Test
    void everySeriesKeepsItsLastWeeksOfHistoryToDrawThem() {
        assertThat(Training.train(histories(20, LAST_WEEK), LAST_WEEK).series()).hasSize(32);
        assertThat(Training.train(histories(20, LAST_WEEK), LAST_WEEK).series("O_POS", "RBC").history())
                .hasSize(20).startsWith(5.0, 8.0).endsWith(62.0);
        assertThat(Training.train(histories(30, LAST_WEEK), LAST_WEEK).series("O_POS", "RBC").history())
                .as("26 at most").hasSize(26).startsWith(17.0).endsWith(92.0);
    }

    @Test
    void withoutFourWeeksInAnySeriesThereIsNothingToMakeAVersionOf() {
        for (List<DemandSeries> few : List.of(DemandSeries.of(List.of(), LAST_WEEK), histories(3, LAST_WEEK))) {
            TrainedModel model = Training.train(few, LAST_WEEK);

            assertThat(model.series()).hasSize(32);
            assertThat(model.hasData()).isFalse();
            assertThat(model.accuracy()).isNull();
            assertThat(model.backtestWeeks()).isZero();
        }
        assertThat(Training.train(histories(4, LAST_WEEK), LAST_WEEK).hasData()).isTrue();
    }

    @Test
    void theFirstModelIsAlwaysTheCurrentOne() {
        List<DemandSeries> histories = histories(20, LAST_WEEK);

        assertThat(Training.improves(Training.train(histories, LAST_WEEK), null, histories)).isTrue();
    }

    @Test
    void theSameHistoryNeverReplacesAModelByItself() {
        List<DemandSeries> histories = histories(20, LAST_WEEK);
        TrainedModel current = Training.train(histories, LAST_WEEK);

        assertThat(Training.improves(Training.train(histories, LAST_WEEK), current, histories)).isFalse();
    }

    @Test
    void oneMoreWeekOfTheSamePatternDoesNotReplaceItEither() {
        TrainedModel current = Training.train(histories(20, LAST_WEEK), LAST_WEEK);
        LocalDate nextWeek = LAST_WEEK.plusWeeks(1);
        List<DemandSeries> today = histories(21, nextWeek);
        TrainedModel candidate = Training.train(today, nextWeek);

        assertThat(candidate.series()).hasSize(32);
        assertThat(candidate.series("O_POS", "RBC").forecast().method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(Training.improves(candidate, current, today)).isFalse();
    }

    @Test
    void aModelWhoseMethodsDoBetterOverTheSameWeeksReplacesTheCurrentOne() {
        List<DemandSeries> histories = histories(20, LAST_WEEK);
        TrainedModel candidate = Training.train(histories, LAST_WEEK);
        // The current model forecasts the growing series with the moving average, which lags behind it.
        TrainedModel current = with(candidate, histories, "O_POS", "RBC", ForecastMethod.MOVING_AVERAGE);

        assertThat(Training.improves(candidate, current, histories)).isTrue();
        assertThat(Training.improves(current, candidate, histories)).as("and not the other way round").isFalse();
    }

    @Test
    void aModelThatForecastsASeriesTheCurrentOneCannotReplacesIt() {
        List<DemandSeries> histories = histories(20, LAST_WEEK);
        TrainedModel candidate = Training.train(histories, LAST_WEEK);
        TrainedModel current = with(candidate, histories, "A_POS", "PLASMA", null);

        assertThat(current.series()).hasSize(32);
        assertThat(current.series("A_POS", "PLASMA").forecast().status()).isEqualTo(ForecastStatus.INSUFFICIENT_DATA);
        assertThat(Training.improves(candidate, current, histories)).isTrue();
    }

    @Test
    void theCurrentModelFittedToTheHistoryOfTodayKeepsItsMethodsAndMovesItsWeeks() {
        List<DemandSeries> before = histories(20, LAST_WEEK);
        TrainedModel current = with(Training.train(before, LAST_WEEK), before, "O_POS", "RBC",
                ForecastMethod.MOVING_AVERAGE);
        LocalDate nextWeek = LAST_WEEK.plusWeeks(1);
        List<DemandSeries> today = histories(21, nextWeek);

        TrainedModel refit = Training.refit(current, today, nextWeek);

        assertThat(refit.series()).hasSize(32);
        assertThat(refit.lastWeek()).isEqualTo(nextWeek);
        assertThat(refit.weeksUsed()).isEqualTo(21);
        ModelSeries series = refit.series("O_POS", "RBC");
        assertThat(series.forecast().method()).as("its method, not the best one").isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(series.lastWeek()).isEqualTo(nextWeek);
        assertThat(series.history()).hasSize(21).endsWith(65.0);
        // The mean of the last eight weeks of today: 44 … 65.
        assertThat(series.forecast().weeks().getFirst().demand()).isEqualTo(54.5);
        assertThat(refit.series("A_POS", "PLASMA").forecast().method()).isEqualTo(ForecastMethod.HOLT);
    }

    @Test
    void aSeriesTheCurrentModelCouldNotForecastStaysWithoutForecastUntilANewModel() {
        List<DemandSeries> histories = histories(20, LAST_WEEK);
        TrainedModel current = with(Training.train(histories, LAST_WEEK), histories, "A_POS", "PLASMA", null);

        TrainedModel refit = Training.refit(current, histories, LAST_WEEK);

        assertThat(refit.series()).hasSize(32);
        assertThat(refit.series("A_POS", "PLASMA").forecast().status()).isEqualTo(ForecastStatus.INSUFFICIENT_DATA);
        assertThat(refit.series("O_POS", "RBC").forecast().method()).isEqualTo(ForecastMethod.HOLT);
    }
}
