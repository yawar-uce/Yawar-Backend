package ec.yawar.analytics.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.ForecastList.Baseline;
import ec.yawar.analytics.domain.model.ForecastList.Item;
import ec.yawar.analytics.domain.model.ForecastList.Week;
import ec.yawar.analytics.domain.model.ForecastList.WeekUnits;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Today is in the week of Monday 27 February 2090; the last whole week is that of 20 February. */
class ForecastListTest {

    private static final LocalDate THIS_WEEK = LocalDate.parse("2090-02-27");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final Instant TRAINED = Instant.parse("2090-02-27T11:00:12Z");
    private static final DataSpan SPAN = new DataSpan(Instant.parse("2087-03-03T05:00:00Z"),
            Instant.parse("2090-03-04T14:59:58Z"));

    /** A forecast in force whose model has only the series given. */
    private static CurrentForecast inForce(LocalDate lastWeek, ModelSeries... series) {
        return new CurrentForecast(Dataset.DEMO, 3, TRAINED, TRAINED.plusSeconds(60),
                new TrainedModel(lastWeek.minusWeeks(147), lastWeek, 148, 8, null, List.of(series)));
    }

    private static SeriesForecast holtWinters(Accuracy baseline) {
        return new SeriesForecast(ForecastStatus.OK, ForecastMethod.HOLT_WINTERS, Map.of("alpha", 0.2), false, 148, 8,
                List.of(new Interval(41.23456, 33.004, 49.4951), new Interval(40, 30.5, 49.5),
                        new Interval(39.999, 28, 52), new Interval(38.5, 25.126, 51.874)),
                new Accuracy(8, 0.14444, 1, 0.13336, 0.75, 10, 80), baseline);
    }

    private static Item item(ForecastList list, String bloodType, String component) {
        List<Item> found = list.items().stream()
                .filter(item -> item.bloodType().equals(bloodType) && item.component().equals(component)).toList();
        assertThat(found).as(bloodType + " " + component).hasSize(1);
        return found.getFirst();
    }

    @Test
    void beforeTheFirstTrainingEveryBloodTypeAndComponentIsThereWithoutData() {
        ForecastList list = ForecastList.of(Dataset.REAL, SPAN, null, THIS_WEEK, null, null);

        assertThat(list.dataset()).isEqualTo(Dataset.REAL);
        assertThat(list.modelVersion()).isNull();
        assertThat(list.trainedAt()).isNull();
        assertThat(list.updatedAt()).isEqualTo(SPAN.updatedAt());
        assertThat(list.dataSince()).isEqualTo(SPAN.dataSince());
        assertThat(list.period()).as("the four weeks a first model would forecast")
                .isEqualTo(new Period(THIS_WEEK, LocalDate.parse("2090-03-26")));
        assertThat(list.items()).hasSize(32);
        assertThat(list.items()).extracting(item -> item.bloodType() + "/" + item.component())
                .startsWith("O_NEG/WHOLE_BLOOD", "O_NEG/RBC", "O_NEG/PLASMA", "O_NEG/PLATELETS", "O_POS/WHOLE_BLOOD")
                .endsWith("AB_POS/PLATELETS");
        assertThat(list.items()).allSatisfy(item -> assertThat(item).isEqualTo(new Item(item.bloodType(),
                item.component(), ForecastStatus.INSUFFICIENT_DATA, null, true, 0, List.of(), null, 0, null, null,
                List.of(), null)));
    }

    @Test
    void aSeriesOfTheModelShowsItsWeeksItsErrorsItsHistoryAndTheBaseline() {
        ModelSeries series = new ModelSeries("O_POS", "RBC", LAST_WEEK,
                holtWinters(new Accuracy(8, 0.23004, 0, 0.21, 0.5, 20, 80)), List.of(38.0, 44.4, 43.5));

        ForecastList list = ForecastList.of(Dataset.DEMO, SPAN, inForce(LAST_WEEK, series), THIS_WEEK, null, null);

        assertThat(list.modelVersion()).isEqualTo(3);
        assertThat(list.trainedAt()).isEqualTo(TRAINED);
        assertThat(list.items()).hasSize(32);
        assertThat(item(list, "O_POS", "RBC")).isEqualTo(new Item("O_POS", "RBC", ForecastStatus.OK,
                ForecastMethod.HOLT_WINTERS, false, 148,
                List.of(new Week(LocalDate.parse("2090-02-27"), 41.23, 33.0, 49.5),
                        new Week(LocalDate.parse("2090-03-06"), 40, 30.5, 49.5),
                        new Week(LocalDate.parse("2090-03-13"), 40, 28, 52),
                        new Week(LocalDate.parse("2090-03-20"), 38.5, 25.13, 51.87)),
                0.1444, 1, 0.1334, 0.75,
                List.of(new WeekUnits(LocalDate.parse("2090-02-06"), 38), new WeekUnits(LocalDate.parse("2090-02-13"), 44),
                        new WeekUnits(LocalDate.parse("2090-02-20"), 44)),
                new Baseline(0.21, 0.23, 0)));
        assertThat(item(list, "O_POS", "PLASMA").status()).as("the model does not have it")
                .isEqualTo(ForecastStatus.INSUFFICIENT_DATA);
    }

    @Test
    void thePeriodIsTheForecastWeeksOfTheModelEvenWhenItWasTrainedWeeksAgo() {
        LocalDate trainedWith = LAST_WEEK.minusWeeks(2);
        ModelSeries series = new ModelSeries("O_POS", "RBC", trainedWith, holtWinters(null), List.of(38.0));

        ForecastList list = ForecastList.of(Dataset.DEMO, SPAN, inForce(trainedWith, series), THIS_WEEK, null, null);

        assertThat(list.period()).isEqualTo(new Period(LocalDate.parse("2090-02-13"), LocalDate.parse("2090-03-12")));
        assertThat(list.items()).hasSize(32);
        assertThat(item(list, "O_POS", "RBC").weeks()).extracting(Week::weekStart)
                .containsExactly(LocalDate.parse("2090-02-13"), LocalDate.parse("2090-02-20"),
                        LocalDate.parse("2090-02-27"), LocalDate.parse("2090-03-06"));
        assertThat(item(list, "O_POS", "RBC").history()).containsExactly(new WeekUnits(trainedWith, 38));
    }

    @Test
    void whenTheMethodIsTheMovingAverageOrThereWasNoBacktestThereIsNoBaseline() {
        ModelSeries series = new ModelSeries("A_NEG", "PLASMA", LAST_WEEK, holtWinters(null), List.of());
        ModelSeries untested = new ModelSeries("A_NEG", "RBC", LAST_WEEK, new SeriesForecast(ForecastStatus.OK,
                ForecastMethod.MOVING_AVERAGE, Map.of("window", 8.0), true, 4, 0,
                List.of(new Interval(2, 0, 4)), null, null), List.of(2.0, 2.0, 2.0, 2.0));

        ForecastList list = ForecastList.of(Dataset.DEMO, SPAN, inForce(LAST_WEEK, series, untested), THIS_WEEK,
                null, null);

        assertThat(list.items()).hasSize(32);
        assertThat(item(list, "A_NEG", "PLASMA").baseline()).isNull();
        assertThat(item(list, "A_NEG", "PLASMA").history()).isEmpty();
        Item withoutBacktest = item(list, "A_NEG", "RBC");
        assertThat(withoutBacktest.status()).isEqualTo(ForecastStatus.OK);
        assertThat(withoutBacktest.shortHistory()).isTrue();
        assertThat(withoutBacktest.mape()).isNull();
        assertThat(withoutBacktest.wape()).isNull();
        assertThat(withoutBacktest.intervalCoverage()).isNull();
        assertThat(withoutBacktest.mapeSkippedWeeks()).isZero();
        assertThat(withoutBacktest.baseline()).isNull();
        assertThat(withoutBacktest.weeks()).containsExactly(new Week(THIS_WEEK, 2, 0, 4));
    }

    @Test
    void aSeriesWithTooLittleHistoryKeepsItsHistoryAndSaysNoNumber() {
        // Two weeks of history in the whole dataset: nothing can be forecast yet.
        TrainedModel model = Training.train(DemandSeries.of(List.of(
                new WeeklyDemand(LAST_WEEK.minusWeeks(1), "AB_NEG", "PLATELETS", 0),
                new WeeklyDemand(LAST_WEEK, "AB_NEG", "PLATELETS", 1)), LAST_WEEK), LAST_WEEK);

        ForecastList list = ForecastList.of(Dataset.REAL, SPAN,
                new CurrentForecast(Dataset.REAL, 1, TRAINED, TRAINED, model), THIS_WEEK, null, null);

        assertThat(list.items()).hasSize(32);
        assertThat(item(list, "AB_NEG", "PLATELETS")).isEqualTo(new Item("AB_NEG", "PLATELETS",
                ForecastStatus.INSUFFICIENT_DATA, null, true, 2, List.of(), null, 0, null, null,
                List.of(new WeekUnits(LAST_WEEK.minusWeeks(1), 0), new WeekUnits(LAST_WEEK, 1)), null));
    }

    @Test
    void itCanBeNarrowedToABloodTypeAComponentOrBoth() {
        ModelSeries series = new ModelSeries("O_POS", "RBC", LAST_WEEK, holtWinters(null), List.of(38.0));
        CurrentForecast forecast = inForce(LAST_WEEK, series);

        ForecastList ofType = ForecastList.of(Dataset.DEMO, SPAN, forecast, THIS_WEEK, "O_POS", null);
        ForecastList ofComponent = ForecastList.of(Dataset.DEMO, SPAN, forecast, THIS_WEEK, null, "RBC");
        ForecastList one = ForecastList.of(Dataset.DEMO, SPAN, forecast, THIS_WEEK, "O_POS", "RBC");

        assertThat(ofType.items()).extracting(item -> item.bloodType() + "/" + item.component())
                .containsExactly("O_POS/WHOLE_BLOOD", "O_POS/RBC", "O_POS/PLASMA", "O_POS/PLATELETS");
        assertThat(ofComponent.items()).extracting(Item::bloodType).containsExactly("O_NEG", "O_POS", "A_NEG",
                "A_POS", "B_NEG", "B_POS", "AB_NEG", "AB_POS");
        assertThat(ofComponent.items()).extracting(Item::component).containsOnly("RBC");
        assertThat(one.items()).extracting(Item::status).containsExactly(ForecastStatus.OK);
        assertThat(one.period()).isEqualTo(ofType.period());
    }

    @Test
    void theFiguresAreShownWithTwoDecimalsAndTheFractionsWithFour() {
        assertThat(Figures.units(41.23456)).isEqualTo(41.23);
        assertThat(Figures.units(49.4951)).isEqualTo(49.5);
        assertThat(Figures.units(0)).isZero();
        assertThat(Figures.fraction(0.13336)).isEqualTo(0.1334);
        assertThat(Figures.fraction(1.0)).isEqualTo(1.0);
        assertThat(Figures.fraction(null)).isNull();
    }
}
