package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.Period;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** RN-01: the minimum interval is configurable, counted in calendar months, and the longer one when sex is unknown. */
class MinimumIntervalPolicyTest {

    private final MinimumIntervalPolicy policy = MinimumIntervalPolicy.defaults();

    @Test
    void theDefaultsAreThreeMonthsForMenAndFourForWomen() {
        LocalDate donated = LocalDate.of(2026, 6, 15);

        assertThat(policy.earliestNextDonation(donated, Sex.MALE)).isEqualTo(LocalDate.of(2026, 9, 15));
        assertThat(policy.earliestNextDonation(donated, Sex.FEMALE)).isEqualTo(LocalDate.of(2026, 10, 15));
    }

    @Test
    void anUnknownSexGetsTheLongerInterval() {
        LocalDate donated = LocalDate.of(2026, 6, 15);

        assertThat(policy.earliestNextDonation(donated, null)).isEqualTo(LocalDate.of(2026, 10, 15));
     
        var inverted = new MinimumIntervalPolicy(Period.ofMonths(6), Period.ofMonths(2));
        assertThat(inverted.earliestNextDonation(donated, null)).isEqualTo(LocalDate.of(2026, 12, 15));
    }

    @ParameterizedTest
    @CsvSource({
            "2026-11-30, MALE,   2027-02-28",
            "2026-10-31, MALE,   2027-01-31",
            "2026-10-31, FEMALE, 2027-02-28",
            "2027-10-31, FEMALE, 2028-02-29",
            "2026-12-31, MALE,   2027-03-31"})
    void aMonthEndClampsToTheLastDayOfTheMonth(LocalDate donated, Sex sex, LocalDate expected) {
        assertThat(policy.earliestNextDonation(donated, sex)).isEqualTo(expected);
    }

    @Test
    void theIntervalsAreConfigurable() {
        var custom = new MinimumIntervalPolicy(Period.ofMonths(2), Period.ofMonths(5));

        assertThat(custom.earliestNextDonation(LocalDate.of(2026, 1, 10), Sex.MALE)).isEqualTo(LocalDate.of(2026, 3, 10));
        assertThat(custom.earliestNextDonation(LocalDate.of(2026, 1, 10), Sex.FEMALE)).isEqualTo(LocalDate.of(2026, 6, 10));
    }

    @Test
    void aDonorWithoutDonationsIsEligible() {
        assertThat(policy.evaluate(null, Sex.FEMALE, LocalDate.of(2026, 12, 1))).isEqualTo(DonorEligibility.ALWAYS_ELIGIBLE);
    }

    @Test
    void theDonorIsDeferredUntilTheDayTheIntervalEnds() {
        LocalDate donated = LocalDate.of(2026, 9, 1);

        assertThat(policy.evaluate(donated, Sex.MALE, LocalDate.of(2026, 11, 30)))
                .isEqualTo(DonorEligibility.deferredUntil(LocalDate.of(2026, 12, 1)));
        assertThat(policy.evaluate(donated, Sex.MALE, LocalDate.of(2026, 12, 1))).isEqualTo(DonorEligibility.ALWAYS_ELIGIBLE);
        assertThat(policy.evaluate(donated, Sex.MALE, LocalDate.of(2027, 3, 1))).isEqualTo(DonorEligibility.ALWAYS_ELIGIBLE);
    }

    @Test
    void aWomanIsDeferredOneMonthLongerThanAMan() {
        LocalDate donated = LocalDate.of(2026, 9, 1);
        LocalDate today = LocalDate.of(2026, 12, 1);

        assertThat(policy.evaluate(donated, Sex.MALE, today).eligible()).isTrue();
        assertThat(policy.evaluate(donated, Sex.FEMALE, today))
                .isEqualTo(DonorEligibility.deferredUntil(LocalDate.of(2027, 1, 1)));
        assertThat(policy.evaluate(donated, null, today).eligible()).isFalse();
    }

    @Test
    void anIntervalThatIsNotPositiveIsRejectedAtStartup() {
        assertThatThrownBy(() -> new MinimumIntervalPolicy(Period.ZERO, Period.ofMonths(4)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MinimumIntervalPolicy(Period.ofMonths(3), Period.ofMonths(-4)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MinimumIntervalPolicy(null, Period.ofMonths(4)))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void anIntervalInYearsIsNormalisedToMonths() {
        var yearly = new MinimumIntervalPolicy(Period.ofYears(1), Period.of(1, 6, 0));

        assertThat(yearly.earliestNextDonation(LocalDate.of(2026, 1, 15), Sex.MALE)).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(yearly.earliestNextDonation(LocalDate.of(2026, 1, 15), Sex.FEMALE))
                .isEqualTo(LocalDate.of(2027, 7, 15));
    }

    @Test
    void anIntervalWithDaysIsRejectedAtStartupNamingTheProperty() {
        assertThatThrownBy(() -> new MinimumIntervalPolicy(Period.ofDays(90), Period.ofMonths(4)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("yawar.donors.eligibility.min-interval.male")
                .hasMessageContaining("whole number of months");
        assertThatThrownBy(() -> new MinimumIntervalPolicy(Period.ofMonths(3), Period.of(0, 4, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("yawar.donors.eligibility.min-interval.female");
    }
}
