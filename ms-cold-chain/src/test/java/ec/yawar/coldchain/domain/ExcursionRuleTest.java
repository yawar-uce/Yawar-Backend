package ec.yawar.coldchain.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.coldchain.domain.ExcursionRule.Close;
import ec.yawar.coldchain.domain.ExcursionRule.Exceed;
import ec.yawar.coldchain.domain.ExcursionRule.Open;
import ec.yawar.coldchain.domain.ExcursionRule.OpenExcursion;
import ec.yawar.coldchain.domain.ExcursionRule.Sample;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExcursionRuleTest {

    static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");
    /** Range 2 to 6; alert on the first out-of-range reading, allowed time 30 s. */
    private final ExcursionRule rule = rule(Duration.ZERO, Duration.ofSeconds(30));

    private static ExcursionRule rule(Duration alertAfter, Duration allowedTime) {
        return new ExcursionRule(alertAfter, allowedTime, Duration.ofMinutes(15), Duration.ofMinutes(5),
                Duration.ofHours(1));
    }

    /** Pairs of (seconds after T0, temperature). */
    private static List<Sample> samples(double... secondsAndTemperatures) {
        List<Sample> samples = new ArrayList<>();
        for (int i = 0; i < secondsAndTemperatures.length; i += 2) {
            samples.add(new Sample(T0.plusMillis(Math.round(secondsAndTemperatures[i] * 1000)),
                    secondsAndTemperatures[i + 1]));
        }
        return samples;
    }

    private List<ExcursionRule.Transition> evaluate(List<Sample> samples) {
        return rule.evaluate(2, 6, samples, Optional.empty());
    }

    private static Instant at(long seconds) {
        return T0.plusSeconds(seconds);
    }

    @Test
    void theFirstOutOfRangeReadingOpensTheExcursionAtThatReading() {
        assertThat(evaluate(samples(0, 4.0, 10, 8.0, 25, 8.2)))
                .containsExactly(new Open(at(10), at(10), 8.0));
    }

    @Test
    void exceedingTheAllowedTimeIsASecondTransitionAtTheReadingThatReachesIt() {
        assertThat(evaluate(samples(0, 4.0, 10, 8.0, 25, 8.2, 40, 8.4, 55, 8.6)))
                .containsExactly(new Open(at(10), at(10), 8.0), new Exceed(at(10), at(40), 8.4));
    }

    @Test
    void justUnderTheAllowedTimeDoesNotExceedAndExactlyItDoes() {
        assertThat(evaluate(samples(0, 8.0, 29.999, 8.0))).hasSize(1);
        assertThat(evaluate(samples(0, 8.0, 30, 8.0))).hasSize(2).last().isInstanceOf(Exceed.class);
    }

    @Test
    void theRangeLimitsAreInRange() {
        assertThat(evaluate(samples(0, 6.0, 60, 6.0, 120, 2.0, 180, 2.0))).isEmpty();
        assertThat(evaluate(samples(0, 6.01, 60, 6.01))).hasSize(2);
        assertThat(evaluate(samples(0, 1.99, 60, 1.99))).hasSize(2);
    }

    @Test
    void aPositiveAlertAfterIsFlappingProtectionForTheAlertOnly() {
        ExcursionRule filtered = rule(Duration.ofSeconds(20), Duration.ofSeconds(30));

        assertThat(filtered.evaluate(2, 6, samples(0, 8.0, 19, 8.0), Optional.empty())).isEmpty();
        assertThat(filtered.evaluate(2, 6, samples(0, 8.0, 20, 8.0, 30, 8.1), Optional.empty()))
                .containsExactly(new Open(at(0), at(20), 8.0), new Exceed(at(0), at(30), 8.1));
    }

    @Test
    void bothThresholdsMayCoincide() {
        ExcursionRule instant = rule(Duration.ZERO, Duration.ZERO);

        assertThat(instant.evaluate(2, 6, samples(0, 8.0), Optional.empty()))
                .containsExactly(new Open(at(0), at(0), 8.0), new Exceed(at(0), at(0), 8.0));
    }

    @Test
    void theFirstReadingBackInRangeClosesAtThatReading() {
        assertThat(evaluate(samples(0, 8.0, 40, 8.2, 50, 5.9, 60, 4.0)))
                .containsExactly(new Open(at(0), at(0), 8.0), new Exceed(at(0), at(40), 8.2), new Close(at(50)));
    }

    @Test
    void anExcursionThatBeginsAndEndsInsideTheWindowIsStillFound() {
        // The newest reading is in range: a rule that only looked at the latest state would miss it.
        assertThat(evaluate(samples(0, 4.0, 10, 8.0, 50, 8.1, 60, 4.0, 70, 4.1))).hasSize(3);
    }

    @Test
    void anOpenExcursionIsNotOpenedAgainAndExceedsOnlyOnce() {
        assertThat(rule.evaluate(2, 6, samples(0, 8.0, 40, 8.2, 120, 8.4), Optional.of(new OpenExcursion(at(0), false))))
                .containsExactly(new Exceed(at(0), at(40), 8.2));
        assertThat(rule.evaluate(2, 6, samples(0, 8.0, 40, 8.2, 120, 8.4), Optional.of(new OpenExcursion(at(0), true))))
                .isEmpty();
    }

    @Test
    void anOpenExcursionClosesWithTheFirstInRangeReadingAfterItsStart() {
        assertThat(rule.evaluate(2, 6, samples(0, 8.0, 40, 8.2, 100, 4.0, 110, 4.1),
                Optional.of(new OpenExcursion(at(0), true)))).containsExactly(new Close(at(100)));
    }

    @Test
    void inRangeReadingsFromBeforeTheStartNeverCloseIt() {
        // The window starts a lookback before the oldest new reading: the in-range readings at -60 s and at the very
        // start belong to the time before the excursion and must not end it (phantom close).
        List<Sample> window = samples(-60, 4.0, 0, 4.1, 10, 8.0, 20, 8.1);

        assertThat(rule.evaluate(2, 6, window, Optional.of(new OpenExcursion(at(10), false)))).isEmpty();
        assertThat(rule.evaluate(2, 6, samples(10, 4.0, 20, 8.0), Optional.of(new OpenExcursion(at(10), false))))
                .as("a reading AT the start is not after it").isEmpty();
        assertThat(rule.evaluate(2, 6, samples(-60, 4.0, 10, 8.0, 20, 4.2),
                Optional.of(new OpenExcursion(at(10), false)))).containsExactly(new Close(at(20)));
    }

    @Test
    void inRangeWithNothingOpenIsNothing() {
        assertThat(evaluate(samples(0, 4.0, 60, 4.5, 120, 5.0))).isEmpty();
    }

    @Test
    void everyLeaveOfTheRangeIsAnExcursionButOnlyALongOneExceedsTheAllowedTime() {
        // Out for 10 s, in, out for 10 s, in: three alerts, none of them reaches 30 s.
        List<ExcursionRule.Transition> flapping = evaluate(
                samples(0, 4.0, 10, 7.0, 20, 7.2, 25, 4.0, 40, 7.1, 50, 7.0, 55, 4.0, 70, 7.2, 80, 4.2));

        assertThat(flapping).hasSize(6);
        assertThat(flapping).noneMatch(t -> t instanceof Exceed);
        // After a recovery the next run counts from its own first reading.
        assertThat(evaluate(samples(0, 8.0, 40, 8.0, 50, 4.0, 60, 8.0, 85, 8.1)))
                .containsExactly(new Open(at(0), at(0), 8.0), new Exceed(at(0), at(40), 8.0), new Close(at(50)),
                        new Open(at(60), at(60), 8.0));
    }

    @Test
    void oldHistoryIsNeverDiscardedTheCallerFlagsItAsLate() {
        Instant old = T0.minus(Duration.ofDays(2));
        List<Sample> history = List.of(new Sample(old, 9.0), new Sample(old.plusSeconds(60), 9.0));

        assertThat(rule.evaluate(2, 6, history, Optional.empty())).hasSize(2);
        assertThat(rule.isLate(old, T0)).isTrue();
        assertThat(rule.isLate(T0.minus(Duration.ofMinutes(15)), T0)).isFalse();
        assertThat(rule.isLate(T0.minus(Duration.ofMinutes(15)).minusMillis(1), T0)).isTrue();
    }

    @Test
    void theWindowIsBoundedAboveAndBelowWhateverTheAgeOfTheReadings() {
        assertThat(rule.windowStart(T0, T0.plusSeconds(10))).isEqualTo(T0.minus(Duration.ofMinutes(5)));
        assertThat(rule.windowEnd(T0)).isEqualTo(T0.plus(Duration.ofMinutes(5)));
        // A reading three days late does not drag the window three days back.
        assertThat(rule.windowStart(T0.minus(Duration.ofDays(3)), T0))
                .isEqualTo(T0.minus(Duration.ofHours(1)).minus(Duration.ofMinutes(5)));
    }

    @Test
    void theConfigurationIsValidated() {
        Duration m = Duration.ofMinutes(1);
        assertThatThrownBy(() -> new ExcursionRule(Duration.ofSeconds(-1), m, m, m, m))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExcursionRule(Duration.ZERO, Duration.ofSeconds(-1), m, m, m))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExcursionRule(Duration.ZERO, m, Duration.ZERO, m, m))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExcursionRule(Duration.ZERO, m, m, Duration.ZERO, m))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExcursionRule(Duration.ZERO, m, m, m, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExcursionRule(Duration.ofMinutes(2), m, m, m, m))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("alert-after");
        assertThatThrownBy(() -> new ExcursionRule(Duration.ZERO, Duration.ofMinutes(2), m, m, m))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("lookback");
    }
}
