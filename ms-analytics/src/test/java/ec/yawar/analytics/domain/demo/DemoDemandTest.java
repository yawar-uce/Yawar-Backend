package ec.yawar.analytics.domain.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DemoDemandTest {

    private static final long SEED = 20260101L;
    /** A Wednesday; its week starts on Monday 20 February 2090. */
    private static final LocalDate LAST = LocalDate.parse("2090-02-22");
    private static final LocalDate LAST_MONDAY = LocalDate.parse("2090-02-20");

    private final List<WeeklyDemand> demand = DemoDemand.generate(SEED, LAST);

    /** What the whole network asked for, week by week. */
    private Map<LocalDate, Long> network() {
        return demand.stream().collect(Collectors.groupingBy(WeeklyDemand::weekStart, TreeMap::new,
                Collectors.summingLong(WeeklyDemand::units)));
    }

    private double share(java.util.function.Function<WeeklyDemand, String> by, String value) {
        double all = demand.stream().mapToLong(WeeklyDemand::units).sum();
        return demand.stream().filter(week -> by.apply(week).equals(value)).mapToLong(WeeklyDemand::units).sum() / all;
    }

    @Test
    void theSameSeedAlwaysGivesTheSameFigures() {
        assertThat(DemoDemand.generate(SEED, LAST)).isEqualTo(demand).isNotEmpty();
        assertThat(DemoDemand.generate(SEED, LAST_MONDAY)).as("any day of the last week").isEqualTo(demand);
    }

    @Test
    void anotherSeedGivesOtherFigures() {
        List<WeeklyDemand> other = DemoDemand.generate(SEED + 1, LAST);

        assertThat(other).hasSameSizeAs(demand).isNotEqualTo(demand);
    }

    @Test
    void itIsThreeYearsOfMondaysForEveryBloodTypeAndComponent() {
        Map<String, List<WeeklyDemand>> series = demand.stream()
                .collect(Collectors.groupingBy(week -> week.bloodType() + "/" + week.component()));

        assertThat(series).hasSize(32);
        assertThat(demand).hasSize(32 * 156);
        series.forEach((name, weeks) -> {
            assertThat(weeks).as(name).hasSize(156);
            assertThat(weeks.getLast().weekStart()).as(name).isEqualTo(LAST_MONDAY);
            for (int i = 0; i < weeks.size(); i++) {
                assertThat(weeks.get(i).weekStart()).as(name).isEqualTo(LAST_MONDAY.minusWeeks(155L - i));
                assertThat(weeks.get(i).weekStart().getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
                assertThat(weeks.get(i).units()).as(name).isNotNegative();
            }
        });
    }

    @Test
    void theBloodTypesAndComponentsHaveThePlausibleSharesOfTheNetwork() {
        assertThat(share(WeeklyDemand::bloodType, "O_POS")).isCloseTo(0.70, within(0.01));
        assertThat(share(WeeklyDemand::bloodType, "A_POS")).isCloseTo(0.17, within(0.01));
        assertThat(share(WeeklyDemand::bloodType, "B_POS")).isCloseTo(0.07, within(0.01));
        assertThat(share(WeeklyDemand::bloodType, "O_NEG")).isCloseTo(0.03, within(0.005));
        assertThat(share(WeeklyDemand::bloodType, "AB_NEG")).isLessThan(0.005);
        assertThat(share(WeeklyDemand::component, "RBC")).isCloseTo(0.55, within(0.01));
        assertThat(share(WeeklyDemand::component, "WHOLE_BLOOD")).isCloseTo(0.05, within(0.01));
        assertThat(DemoDemand.BLOOD_TYPE_SHARE.values().stream().mapToDouble(Double::doubleValue).sum())
                .isCloseTo(1.0, within(1e-9));
        assertThat(DemoDemand.COMPONENT_SHARE.values().stream().mapToDouble(Double::doubleValue).sum())
                .isCloseTo(1.0, within(1e-9));
    }

    @Test
    void theDemandGrowsFromYearToYear() {
        List<Long> weeks = List.copyOf(network().values());
        assertThat(weeks).hasSize(156);
        double first = weeks.subList(0, 52).stream().mapToLong(Long::longValue).average().orElseThrow();
        double third = weeks.subList(104, 156).stream().mapToLong(Long::longValue).average().orElseThrow();

        assertThat(first).as("units a week in the first year").isBetween(550.0, 700.0);
        // Six per cent a year, two years apart.
        assertThat(third / first).isCloseTo(1.06 * 1.06, within(0.03));
    }

    @Test
    void theYearHasItsSeasonsDecemberAboveAndCarnivalBelow() {
        Map<LocalDate, Long> network = network();
        assertThat(network).hasSize(156);
        for (int year = 0; year < 3; year++) {
            List<Map.Entry<LocalDate, Long>> weeks = List.copyOf(network.entrySet()).subList(52 * year, 52 * year + 52);
            double average = weeks.stream().mapToLong(Map.Entry::getValue).average().orElseThrow();
            double december = weeks.stream().filter(week -> week.getKey().getDayOfYear() > 336)
                    .mapToLong(Map.Entry::getValue).average().orElseThrow();
            double carnival = weeks.stream().filter(week -> (week.getKey().getDayOfYear() - 1) / 7 >= 6
                    && (week.getKey().getDayOfYear() - 1) / 7 <= 8).mapToLong(Map.Entry::getValue).average().orElseThrow();

            assertThat(december / average).as("December of year " + year).isGreaterThan(1.08);
            assertThat(carnival / average).as("Carnival of year " + year).isLessThan(0.90);
        }
        assertThat(DemoDemand.season(LocalDate.parse("2088-12-13"))).as("the same week of another year")
                .isEqualTo(DemoDemand.season(LocalDate.parse("2089-12-12")))
                .isGreaterThan(DemoDemand.season(LocalDate.parse("2089-02-14")));
    }

    @Test
    void theFiguresAreTheExpectationPlusNoiseNotTheExpectationItself() {
        List<Map.Entry<LocalDate, Long>> weeks = List.copyOf(network().entrySet());
        double sumOfSquares = 0;
        int exact = 0;
        for (int week = 0; week < weeks.size(); week++) {
            double expected = DemoDemand.expected(week, weeks.get(week).getKey());
            double deviation = (weeks.get(week).getValue() - expected) / Math.sqrt(expected);
            sumOfSquares += deviation * deviation;
            exact += Math.abs(weeks.get(week).getValue() - expected) < 0.5 ? 1 : 0;
        }

        // The noise of a week is DISPERSION times the square root of what was expected.
        assertThat(Math.sqrt(sumOfSquares / weeks.size())).isBetween(0.9, 1.7);
        assertThat(exact).as("weeks that fall exactly on the expectation").isLessThan(20);
    }

    @Test
    void aRareSeriesHasManyWeeksOfZeroAndACommonOneNone() {
        long zerosOfTheRarest = demand.stream().filter(week -> week.bloodType().equals("AB_NEG")
                && week.component().equals("WHOLE_BLOOD") && week.units() == 0).count();
        long zerosOfTheMostCommon = demand.stream().filter(week -> week.bloodType().equals("O_POS")
                && week.component().equals("RBC") && week.units() == 0).count();

        assertThat(zerosOfTheRarest).isGreaterThan(100);
        assertThat(zerosOfTheMostCommon).isZero();
    }
}
