package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class DemandSeriesTest {

    private static final LocalDate W1 = LocalDate.parse("2090-01-30");
    private static final LocalDate W2 = W1.plusWeeks(1);
    private static final LocalDate W3 = W1.plusWeeks(2);
    private static final LocalDate W4 = W1.plusWeeks(3);

    private static DemandSeries of(List<DemandSeries> series, String bloodType, String component) {
        return series.stream().filter(one -> one.bloodType().equals(bloodType) && one.component().equals(component))
                .findFirst().orElseThrow(() -> new AssertionError("no series of " + bloodType + " " + component));
    }

    @Test
    void thereAreAlwaysThe32SeriesInTheOrderOfTheContract() {
        List<DemandSeries> series = DemandSeries.of(List.of(new WeeklyDemand(W2, "A_POS", "RBC", 5)), W4);

        assertThat(series).hasSize(32);
        assertThat(series).extracting(one -> one.bloodType() + " " + one.component()).startsWith(
                "O_NEG WHOLE_BLOOD", "O_NEG RBC", "O_NEG PLASMA", "O_NEG PLATELETS", "O_POS WHOLE_BLOOD")
                .endsWith("AB_POS PLASMA", "AB_POS PLATELETS").doesNotHaveDuplicates();
    }

    @Test
    void aWeekWithoutDemandIsZeroFromTheFirstWeekTheDatasetKnowsOf() {
        List<DemandSeries> series = DemandSeries.of(List.of(
                new WeeklyDemand(W2, "A_POS", "RBC", 5),
                new WeeklyDemand(W4, "A_POS", "RBC", 7),
                new WeeklyDemand(W3, "O_NEG", "PLASMA", 2)), W4);

        // Nothing is known of the week before the first demand: the series do not start there.
        assertThat(of(series, "A_POS", "RBC").firstWeek()).isEqualTo(W2);
        assertThat(of(series, "A_POS", "RBC").units()).containsExactly(5.0, 0.0, 7.0);
        assertThat(of(series, "O_NEG", "PLASMA").units()).containsExactly(0.0, 2.0, 0.0);
        assertThat(of(series, "B_NEG", "PLATELETS").units()).as("never asked for").containsExactly(0.0, 0.0, 0.0);
        assertThat(of(series, "B_NEG", "PLATELETS").firstWeek()).isEqualTo(W2);
        assertThat(of(series, "A_POS", "RBC").history()).containsExactly(5, 0, 7);
    }

    @Test
    void theSeriesGoOnWithZerosUpToTheLastWholeWeek() {
        List<DemandSeries> series = DemandSeries.of(List.of(new WeeklyDemand(W1, "O_POS", "RBC", 9)), W4);

        assertThat(of(series, "O_POS", "RBC").units()).containsExactly(9.0, 0.0, 0.0, 0.0);
    }

    @Test
    void whatCameAfterTheLastWholeWeekIsNotThere() {
        List<DemandSeries> series = DemandSeries.of(List.of(
                new WeeklyDemand(W1, "O_POS", "RBC", 9),
                new WeeklyDemand(W4, "O_POS", "RBC", 100)), W3);

        assertThat(of(series, "O_POS", "RBC").units()).containsExactly(9.0, 0.0, 0.0);
    }

    @Test
    void rowsOfTheSameWeekAddUpAndThoseOfNoKnownSeriesAreLeftOut() {
        List<DemandSeries> series = DemandSeries.of(List.of(
                new WeeklyDemand(W2, "O_POS", "RBC", 4),
                new WeeklyDemand(W2, "O_POS", "RBC", 6),
                new WeeklyDemand(W1, "", "RBC", 50),
                new WeeklyDemand(W1, "O_POS", "CRYO", 50)), W2);

        assertThat(of(series, "O_POS", "RBC").firstWeek()).as("the unknown rows do not move the start").isEqualTo(W2);
        assertThat(of(series, "O_POS", "RBC").units()).containsExactly(10.0);
        assertThat(series).hasSize(32);
    }

    @Test
    void withoutAnyDemandTheSeriesAreThereAndEmpty() {
        List<DemandSeries> series = DemandSeries.of(List.of(), W4);

        assertThat(series).hasSize(32).allSatisfy(one -> {
            assertThat(one.units()).isEmpty();
            assertThat(one.firstWeek()).isNull();
            assertThat(one.history()).isEmpty();
        });
    }
}
