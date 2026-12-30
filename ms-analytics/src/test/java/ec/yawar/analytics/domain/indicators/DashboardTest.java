package ec.yawar.analytics.domain.indicators;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.indicators.Dashboard.Demand;
import ec.yawar.analytics.domain.indicators.Dashboard.Donations;
import ec.yawar.analytics.domain.indicators.Dashboard.Expiry;
import ec.yawar.analytics.domain.indicators.Dashboard.WeekCount;
import ec.yawar.analytics.domain.indicators.Dashboard.WeekUnits;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DashboardTest {

    private static final LocalDate FIRST = LocalDate.parse("2090-02-20");
    private static final LocalDate SECOND = LocalDate.parse("2090-02-27");
    private static final LocalDate THIRD = LocalDate.parse("2090-03-06");
    /** Three weeks: from a Tuesday to a Monday. */
    private static final Period PERIOD = new Period(LocalDate.parse("2090-02-21"), THIRD);

    @Test
    void aWeekWithoutDonationsHasZeroAndIsNotLeftOut() {
        Donations donations = Donations.of(PERIOD, Map.of(THIRD, 4L, FIRST, 2L));

        assertThat(donations.byWeek()).containsExactly(new WeekCount(FIRST, 2), new WeekCount(SECOND, 0),
                new WeekCount(THIRD, 4));
        assertThat(donations.total()).isEqualTo(6);
    }

    @Test
    void withoutDonationsEveryWeekOfThePeriodIsStillThere() {
        Donations donations = Donations.of(PERIOD, Map.of());

        assertThat(donations.byWeek()).extracting(WeekCount::weekStart).containsExactly(FIRST, SECOND, THIRD);
        assertThat(donations.total()).isZero();
    }

    @Test
    void theExpiryRateIsExpiredOverEnded() {
        assertThat(Expiry.of(3, 40)).isEqualTo(new Expiry(3, 40, 0.075));
        assertThat(Expiry.of(0, 5).rate()).isEqualTo(0.0);
    }

    @Test
    void theExpiryRateIsUnknownWhenNothingEnded() {
        assertThat(Expiry.of(0, 0)).isEqualTo(new Expiry(0, 0, null));
    }

    @Test
    void theDemandHasEveryWeekAndAddsItsUnits() {
        Demand demand = Demand.of(PERIOD, 7, Map.of(SECOND, 13L), 3, 5.5, 20.0);

        assertThat(demand.byWeek()).containsExactly(new WeekUnits(FIRST, 0), new WeekUnits(SECOND, 13),
                new WeekUnits(THIRD, 0));
        assertThat(demand).extracting(Demand::requests, Demand::units, Demand::delivered,
                Demand::medianHoursToDelivery, Demand::p90HoursToDelivery).containsExactly(7L, 13L, 3L, 5.5, 20.0);
    }

    @Test
    void withoutDeliveriesTheHoursAreUnknownNotZero() {
        Demand demand = Demand.of(PERIOD, 2, Map.of(SECOND, 5L), 0, Double.NaN, 0.0);

        assertThat(demand.medianHoursToDelivery()).isNull();
        assertThat(demand.p90HoursToDelivery()).isNull();
        assertThat(demand.byWeek()).hasSize(3);
    }
}
