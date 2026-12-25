package ec.yawar.analytics.domain.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class PeriodTest {

    private static final LocalDate TODAY = LocalDate.parse("2090-03-04");

    @Test
    void todayIsTheDateOfTheNetworkNotTheOneOfUtc() {
        // 03:00 UTC of the 5th is still 22:00 of the 4th in Guayaquil.
        Clock lateEvening = Clock.fixed(Instant.parse("2090-03-05T03:00:00Z"), ZoneOffset.UTC);
        Clock nextMorning = Clock.fixed(Instant.parse("2090-03-05T05:00:00Z"), ZoneOffset.UTC);

        assertThat(Period.today(lateEvening)).isEqualTo(TODAY);
        assertThat(Period.today(nextMorning)).isEqualTo(TODAY.plusDays(1));
    }

    @Test
    void withoutDatesItIsTheLastThirtyDaysUpToToday() {
        Period period = Period.of(null, null, TODAY);

        assertThat(period.to()).isEqualTo(TODAY);
        assertThat(period.from()).isEqualTo(LocalDate.parse("2090-02-03"));
        assertThat(period.from().datesUntil(period.to().plusDays(1))).hasSize(30);
    }

    @Test
    void aMissingDateIsCompletedFromTheOther() {
        assertThat(Period.of(LocalDate.parse("2090-01-10"), null, TODAY))
                .isEqualTo(new Period(LocalDate.parse("2090-01-10"), TODAY));
        assertThat(Period.of(null, LocalDate.parse("2090-01-30"), TODAY))
                .isEqualTo(new Period(LocalDate.parse("2090-01-01"), LocalDate.parse("2090-01-30")));
    }

    @Test
    void aDateAfterTodayIsAccepted() {
        assertThatCode(() -> Period.of(TODAY, TODAY.plusDays(10), TODAY)).doesNotThrowAnyException();
        assertThat(Period.of(TODAY, TODAY.plusDays(10), TODAY).to()).isEqualTo(TODAY.plusDays(10));
    }

    @Test
    void theLastDateCannotBeBeforeTheFirst() {
        InvalidPeriodException inverted = catchThrowableOfType(InvalidPeriodException.class,
                () -> Period.of(TODAY, TODAY.minusDays(1), TODAY));

        assertThat(inverted).isNotNull();
        assertThat(inverted.reason()).isEqualTo(InvalidPeriodException.Reason.INVERTED);
        assertThat(Period.of(TODAY, TODAY, TODAY).weeks()).as("one day is a period").hasSize(1);
    }

    @Test
    void aPeriodHasAtMost366Days() {
        LocalDate from = LocalDate.parse("2089-03-04");

        assertThat(Period.of(from, from.plusDays(365), TODAY).from().datesUntil(from.plusDays(366))).hasSize(366);
        InvalidPeriodException tooLong = catchThrowableOfType(InvalidPeriodException.class,
                () -> Period.of(from, from.plusDays(366), TODAY));
        assertThat(tooLong).isNotNull();
        assertThat(tooLong.reason()).isEqualTo(InvalidPeriodException.Reason.TOO_LONG);
        // Only a date to start from: up to today, which can be too far.
        InvalidPeriodException fromLongAgo = catchThrowableOfType(InvalidPeriodException.class,
                () -> Period.of(LocalDate.parse("2080-01-01"), null, TODAY));
        assertThat(fromLongAgo).isNotNull();
        assertThat(fromLongAgo.reason()).isEqualTo(InvalidPeriodException.Reason.TOO_LONG);
    }

    @Test
    void onlyAPeriodThatIsAskedForHasALimit() {
        LocalDate from = LocalDate.parse("2089-03-04");

        // The service itself may describe a longer one: up to the last expiry of the stock, for instance.
        assertThatCode(() -> new Period(from, from.plusDays(800))).doesNotThrowAnyException();
        InvalidPeriodException inverted = catchThrowableOfType(InvalidPeriodException.class,
                () -> new Period(from, from.minusDays(1)));
        assertThat(inverted).isNotNull();
        assertThat(inverted.reason()).isEqualTo(InvalidPeriodException.Reason.INVERTED);
    }

    @Test
    void itStartsAndEndsAtMidnightOfTheNetwork() {
        Period period = new Period(LocalDate.parse("2090-03-01"), LocalDate.parse("2090-03-04"));

        assertThat(period.start()).isEqualTo(Instant.parse("2090-03-01T05:00:00Z"));
        assertThat(period.end()).as("the first instant after the last day").isEqualTo(Instant.parse("2090-03-05T05:00:00Z"));
    }

    @Test
    void itsWeeksGoFromMondayToSunday() {
        // 2090-02-27 and 2090-03-06 are Mondays.
        assertThat(new Period(LocalDate.parse("2090-03-01"), LocalDate.parse("2090-03-06")).weeks())
                .containsExactly(LocalDate.parse("2090-02-27"), LocalDate.parse("2090-03-06"));
        assertThat(new Period(LocalDate.parse("2090-02-27"), LocalDate.parse("2090-03-05")).weeks())
                .as("from a Monday to the Sunday after it").containsExactly(LocalDate.parse("2090-02-27"));
        assertThat(new Period(LocalDate.parse("2090-03-05"), LocalDate.parse("2090-03-05")).weeks())
                .as("a Sunday belongs to the week of the Monday before").containsExactly(LocalDate.parse("2090-02-27"));
        assertThat(Period.weekOf(LocalDate.parse("2090-03-06"))).isEqualTo(LocalDate.parse("2090-03-06"));
    }
}
