package ec.yawar.coldchain.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReadingGeneratorTest {

    static final Instant START = Instant.parse("2026-12-11T10:00:00Z");

    /** 1 reading per second per fridge, window from second 10 for 20 seconds, range 2..6. */
    static SimulatorConfig config(Scenario scenario, int fridges, int scenarioFridges, long seed) {
        return new SimulatorConfig("tcp://x:1883", "", "", SimulatorConfig.derivedIds(seed, fridges), 1.0, seed,
                scenario, scenarioFridges, Duration.ofSeconds(10), Duration.ofSeconds(20), 2, 6, 2.5, 1.5,
                Duration.ZERO);
    }

    private List<Double> series(SimulatorConfig config, int fridge, int ticks) {
        ReadingGenerator generator = new ReadingGenerator(config, START);
        List<Double> values = new ArrayList<>();
        for (int tick = 0; tick < ticks; tick++) {
            generator.temperature(fridge, tick).ifPresent(values::add);
        }
        return values;
    }

    @Test
    void theSameSeedGivesExactlyTheSameReadingsWhateverTheOrder() {
        SimulatorConfig config = config(Scenario.DOOR_OPEN, 3, 3, 7);
        ReadingGenerator one = new ReadingGenerator(config, START);
        ReadingGenerator two = new ReadingGenerator(config, START);

        for (int tick = 59; tick >= 0; tick--) {
            assertThat(one.payload(1, tick)).isEqualTo(two.payload(1, tick));
        }
        assertThat(series(config, 0, 60)).isEqualTo(series(config, 0, 60));
    }

    @Test
    void anotherSeedOrAnotherFridgeGivesOtherNoise() {
        assertThat(series(config(Scenario.NORMAL, 2, 0, 1), 0, 30)).isNotEqualTo(series(config(Scenario.NORMAL, 2, 0, 2), 0, 30));
        assertThat(series(config(Scenario.NORMAL, 2, 0, 1), 0, 30)).isNotEqualTo(series(config(Scenario.NORMAL, 2, 0, 1), 1, 30));
    }

    @Test
    void normalStaysAroundTheMiddleOfTheRange() {
        assertThat(series(config(Scenario.NORMAL, 1, 1, 42), 0, 300)).allSatisfy(t -> assertThat(t).isBetween(3.69, 4.31));
    }

    @Test
    void anExcursionIsAboveTheRangeOnlyDuringItsWindow() {
        SimulatorConfig config = config(Scenario.EXCURSION, 1, 1, 42);
        ReadingGenerator generator = new ReadingGenerator(config, START);

        for (int tick = 0; tick < 60; tick++) {
            double t = generator.temperature(0, tick).orElseThrow();
            if (tick >= 10 && tick < 30) {
                assertThat(t).as("tick %d", tick).isGreaterThanOrEqualTo(6 + 2.5);
            } else {
                assertThat(t).as("tick %d", tick).isBetween(3.69, 4.31);
            }
        }
    }

    @Test
    void aDoorLeftOpenClimbsToAPeakInTheMiddleAndComesBack() {
        SimulatorConfig config = config(Scenario.DOOR_OPEN, 1, 1, 42);
        ReadingGenerator generator = new ReadingGenerator(config, START);

        double before = generator.temperature(0, 5).orElseThrow();
        double peak = generator.temperature(0, 20).orElseThrow();
        double after = generator.temperature(0, 40).orElseThrow();

        assertThat(peak).isGreaterThan(before + 1.0).isLessThanOrEqualTo(4 + 0.3 + 1.5);
        assertThat(after).isBetween(3.69, 4.31);
        // Rising in the first half, falling in the second.
        assertThat(generator.temperature(0, 14).orElseThrow()).isLessThan(generator.temperature(0, 18).orElseThrow());
        assertThat(generator.temperature(0, 22).orElseThrow()).isGreaterThan(generator.temperature(0, 26).orElseThrow());
    }

    @Test
    void aSilentSensorSendsNothingDuringItsWindow() {
        SimulatorConfig config = config(Scenario.SENSOR_SILENCE, 1, 1, 42);
        ReadingGenerator generator = new ReadingGenerator(config, START);

        assertThat(generator.payload(0, 9)).isPresent();
        assertThat(generator.payload(0, 10)).isEmpty();
        assertThat(generator.payload(0, 29)).isEmpty();
        assertThat(generator.payload(0, 30)).isPresent();
    }

    @Test
    void onlyTheFirstFridgesFollowTheScenario() {
        SimulatorConfig config = config(Scenario.EXCURSION, 3, 1, 42);
        ReadingGenerator generator = new ReadingGenerator(config, START);

        assertThat(generator.temperature(0, 15).orElseThrow()).isGreaterThan(8);
        assertThat(generator.temperature(1, 15).orElseThrow()).isLessThan(5);
        assertThat(generator.temperature(2, 15).orElseThrow()).isLessThan(5);
    }

    @Test
    void thePayloadIsTheDocumentedJsonWithDistinctMicrosecondTimestamps() {
        SimulatorConfig fast = new SimulatorConfig("tcp://x:1883", "", "", SimulatorConfig.derivedIds(1, 1), 5.0, 1,
                Scenario.NORMAL, 0, Duration.ZERO, Duration.ZERO, 2, 6, 2.5, 1.5, Duration.ZERO);
        ReadingGenerator generator = new ReadingGenerator(fast, START);

        Optional<String> payload = generator.payload(0, 1);

        assertThat(payload).hasValueSatisfying(p -> assertThat(p)
                .matches("\\{\"ts\":\"2026-12-11T10:00:00\\.200Z\",\"temperature\":\\d+\\.\\d{2}\\}"));
        assertThat(generator.timeOf(0)).isEqualTo(START);
        assertThat(generator.timeOf(5)).isEqualTo(START.plusSeconds(1));
        assertThat(generator.timeOf(3)).isNotEqualTo(generator.timeOf(4));
    }

    @Test
    void derivedIdsAreStableAndDistinct() {
        List<UUID> a = SimulatorConfig.derivedIds(42, 5);

        assertThat(a).isEqualTo(SimulatorConfig.derivedIds(42, 5)).doesNotHaveDuplicates();
        assertThat(a).isNotEqualTo(SimulatorConfig.derivedIds(43, 5));
        assertThat(SimulatorConfig.derivedIds(42, 3)).isEqualTo(a.subList(0, 3));
    }
}
