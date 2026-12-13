package ec.yawar.coldchain.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReadingLimitsTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
    private final ReadingLimits limits = new ReadingLimits(-80, 60, Duration.ofMinutes(5), Duration.ofDays(7));
    private final UUID fridge = UUID.randomUUID();

    private Reading reading(Instant at, double t) {
        return new Reading(fridge, at, t);
    }

    @ParameterizedTest
    @CsvSource({"-80.0", "-30.5", "0", "4.2", "60.0"})
    void acceptsPlausibleTemperaturesIncludingTheBounds(double t) {
        assertThat(limits.rejection(reading(NOW, t), NOW)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"-80.01", "60.01", "1000", "-273"})
    void refusesImplausibleTemperatures(double t) {
        assertThat(limits.rejection(reading(NOW, t), NOW)).contains(ReadingRejection.TEMPERATURE_OUT_OF_RANGE);
    }

    @Test
    void refusesNotANumber() {
        assertThat(limits.rejection(reading(NOW, Double.NaN), NOW)).contains(ReadingRejection.NOT_A_NUMBER);
        assertThat(limits.rejection(reading(NOW, Double.POSITIVE_INFINITY), NOW))
                .contains(ReadingRejection.NOT_A_NUMBER);
    }

    @Test
    void toleratesClockSkewButNotTheFuture() {
        assertThat(limits.rejection(reading(NOW.plus(Duration.ofMinutes(5)), 4), NOW)).isEmpty();
        assertThat(limits.rejection(reading(NOW.plus(Duration.ofMinutes(5)).plusSeconds(1), 4), NOW))
                .contains(ReadingRejection.TIMESTAMP_IN_FUTURE);
    }

    @Test
    void acceptsLateReadingsInsideTheReplayWindowOnly() {
        assertThat(limits.rejection(reading(NOW.minus(Duration.ofDays(7)), 4), NOW)).isEmpty();
        assertThat(limits.rejection(reading(NOW.minus(Duration.ofDays(7)).minusSeconds(1), 4), NOW))
                .contains(ReadingRejection.TIMESTAMP_TOO_OLD);
    }

    @Test
    void theTemperatureRuleAloneIgnoresTheClock() {
        // The processor applies only this one: a replay legitimately delivers old readings.
        assertThat(limits.temperatureRejection(reading(NOW.minus(Duration.ofDays(30)), 4))).isEmpty();
        assertThat(limits.temperatureRejection(reading(NOW, 99))).contains(ReadingRejection.TEMPERATURE_OUT_OF_RANGE);
    }

    @Test
    void aReadingKeepsMicrosecondPrecisionLikeTheColumn() {
        Reading r = reading(Instant.parse("2026-12-11T10:00:00.123456789Z"), 4);

        assertThat(r.measuredAt()).isEqualTo(Instant.parse("2026-12-11T10:00:00.123456Z"));
        assertThat(r).isEqualTo(reading(Instant.parse("2026-12-11T10:00:00.123456999Z"), 4));
    }

    @Test
    void refusesAnInvertedOrNegativeConfiguration() {
        assertThatThrownBy(() -> new ReadingLimits(5, 5, Duration.ZERO, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReadingLimits(0, 5, Duration.ofSeconds(-1), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknownFridgePolicyKeepsOnlyWhenStoring() {
        assertThat(UnknownFridgePolicy.STORE.keeps()).isTrue();
        assertThat(UnknownFridgePolicy.DROP.keeps()).isFalse();
    }
}
