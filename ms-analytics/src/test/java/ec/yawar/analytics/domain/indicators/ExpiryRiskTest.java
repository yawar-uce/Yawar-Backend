package ec.yawar.analytics.domain.indicators;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.indicators.ExpiryRisk.Item;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExpiryRiskTest {

    /** 10:00 of Saturday 4 March 2090 in Guayaquil. */
    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final DataSpan SPAN = new DataSpan(Instant.parse("2090-01-01T00:00:00Z"), NOW.minusSeconds(5));

    @Test
    void aUnitIsAtRiskWhenTheDemandForecastUpToItsExpiryDoesNotReachIt() {
        // Seven units a week: one a day. In FEFO order:
        //   half a day: nothing has been asked for yet            -> at risk
        //   1 day:      one unit asked for, and it is the first   -> used
        //   2 days:     two asked for, this is the second         -> used
        //   2 days:     two asked for, this would be the third    -> at risk
        //   10 days:    ten asked for, this is the third          -> used
        AvailableUnits units = units("O_NEG", "RBC", days(10), days(2), hours(12), days(2), days(1));

        Item item = Item.of(units, 7.0, NOW);

        assertThat(item).isEqualTo(new Item("O_NEG", "RBC", 5, 2, LocalDate.parse("2090-03-04"), 7.0,
                ForecastStatus.OK));
    }

    @Test
    void aUnitThatExpiresUnusedLeavesNoGapInTheQueue() {
        // One unit a week. The first expires on day 6, before anything is asked for; the second, on day 7, is then the
        // first to leave, and the third (day 14) the second.
        Item item = Item.of(units("A_POS", "PLASMA", days(6), days(7), days(14)), 1.0, NOW);

        assertThat(item.unitsAtRisk()).isEqualTo(1);
    }

    @Test
    void withEnoughDemandNothingIsAtRisk() {
        Item item = Item.of(units("O_NEG", "RBC", days(1), days(1), days(2), days(3)), 14.0, NOW);

        assertThat(item.unitsAtRisk()).isZero();
        assertThat(item.available()).isEqualTo(4);
    }

    @Test
    void whenNothingIsExpectedToBeAskedForEveryUnitIsAtRisk() {
        Item item = Item.of(units("AB_NEG", "PLATELETS", days(1), days(300)), 0.0, NOW);

        assertThat(item.unitsAtRisk()).isEqualTo(2);
        assertThat(item.forecastStatus()).isEqualTo(ForecastStatus.OK);
        assertThat(item.weeklyDemand()).isEqualTo(0.0);
    }

    @Test
    void withoutAForecastTheUnitsThatExpireWithinSevenDaysAreAtRisk() {
        Instant lastInstant = NOW.plus(Duration.ofDays(7));
        AvailableUnits units = units("O_POS", "PLATELETS", days(1), lastInstant, lastInstant.plusMillis(1), days(30));

        Item item = Item.of(units, null, NOW);

        assertThat(item).isEqualTo(new Item("O_POS", "PLATELETS", 4, 2, LocalDate.parse("2090-03-05"), null,
                ForecastStatus.INSUFFICIENT_DATA));
    }

    @Test
    void theFirstExpiryIsALocalDateOfTheNetwork() {
        // 03:00 UTC of 6 March is still 22:00 of the 5th in Guayaquil.
        Item item = Item.of(units("O_NEG", "RBC", Instant.parse("2090-03-08T12:00:00Z"),
                Instant.parse("2090-03-06T03:00:00Z")), null, NOW);

        assertThat(item.firstExpiry()).isEqualTo(LocalDate.parse("2090-03-05"));
    }

    @Test
    void theAnswerIsSortedByUnitsAtRiskAndAddsThem() {
        List<AvailableUnits> units = List.of(
                units("O_NEG", "RBC", days(1), days(2)),
                units("AB_POS", "PLATELETS", days(1), days(2), days(3)),
                units("A_POS", "RBC", days(1), days(2)),
                units("A_POS", "PLASMA", days(400)),
                units("B_NEG", "RBC"));
        Map<String, Double> forecast = Map.of("O_NEG", 0.0, "A_POS", 0.0);

        ExpiryRisk risk = ExpiryRisk.of(Dataset.REAL, SPAN, units, series -> forecast.get(series.bloodType()), NOW);

        assertThat(risk.items()).extracting(Item::bloodType, Item::component, Item::unitsAtRisk).containsExactly(
                org.assertj.core.groups.Tuple.tuple("AB_POS", "PLATELETS", 3L),
                org.assertj.core.groups.Tuple.tuple("A_POS", "RBC", 2L),
                org.assertj.core.groups.Tuple.tuple("O_NEG", "RBC", 2L),
                org.assertj.core.groups.Tuple.tuple("A_POS", "PLASMA", 1L));
        assertThat(risk.totalAtRisk()).isEqualTo(8);
        assertThat(risk.dataset()).isEqualTo(Dataset.REAL);
        assertThat(risk.dataSince()).isEqualTo(SPAN.dataSince());
        assertThat(risk.updatedAt()).isEqualTo(SPAN.updatedAt());
        assertThat(risk.period()).as("from today to the last expiry that was looked at, however far")
                .isEqualTo(new Period(LocalDate.parse("2090-03-04"), LocalDate.parse("2091-04-08")));
    }

    @Test
    void withoutUnitsThereIsNothingAtRiskAndThePeriodIsToday() {
        ExpiryRisk risk = ExpiryRisk.of(Dataset.DEMO, DataSpan.nothing(), List.of(), series -> 1.0, NOW);

        assertThat(risk.items()).isEmpty();
        assertThat(risk.totalAtRisk()).isZero();
        assertThat(risk.period()).isEqualTo(new Period(LocalDate.parse("2090-03-04"), LocalDate.parse("2090-03-04")));
        assertThat(risk.dataSince()).isNull();
    }

    private static AvailableUnits units(String bloodType, String component, Instant... expiries) {
        return new AvailableUnits(bloodType, component, List.of(expiries));
    }

    private static Instant days(int days) {
        return NOW.plus(Duration.ofDays(days));
    }

    private static Instant hours(int hours) {
        return NOW.plus(Duration.ofHours(hours));
    }
}
