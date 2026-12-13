package ec.yawar.coldchain.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

class SimulatorRunnerTest {

    record Sent(UUID fridge, String payload) {
    }

    static class Recorder implements ReadingSink {
        final List<Sent> sent = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        @Override
        public void publish(UUID fridgeId, String payload) throws Exception {
            if (failing) {
                throw new java.io.IOException("broker down");
            }
            sent.add(new Sent(fridgeId, payload));
        }
    }

    private static SimulatorRunner runner(SimulatorConfig config, Recorder sink) {
        return new SimulatorRunner(config, new ReadingGenerator(config, ReadingGeneratorTest.START), sink);
    }

    @Test
    void everyTickPublishesOneReadingPerFridgeUnderItsOwnId() {
        SimulatorConfig config = ReadingGeneratorTest.config(Scenario.NORMAL, 3, 0, 5);
        Recorder sink = new Recorder();
        SimulatorRunner runner = runner(config, sink);

        runner.tickOnce();
        runner.tickOnce();

        assertThat(sink.sent).hasSize(6);
        assertThat(sink.sent.stream().map(Sent::fridge).distinct()).containsExactlyInAnyOrderElementsOf(config.fridgeIds());
        assertThat(runner.published()).isEqualTo(6);
    }

    @Test
    void aSilentSensorPublishesNothingAndIsCounted() {
        SimulatorConfig config = ReadingGeneratorTest.config(Scenario.SENSOR_SILENCE, 1, 1, 5);
        Recorder sink = new Recorder();
        SimulatorRunner runner = runner(config, sink);

        for (int i = 0; i < 40; i++) {
            runner.tickOnce();
        }

        // Window is seconds 10..29 at one reading per second.
        assertThat(sink.sent).hasSize(20);
        assertThat(runner.silent()).isEqualTo(20);
    }

    @Test
    void aBrokerFailureIsCountedAndTheRunGoesOn() {
        SimulatorConfig config = ReadingGeneratorTest.config(Scenario.NORMAL, 2, 0, 5);
        Recorder sink = new Recorder();
        SimulatorRunner runner = runner(config, sink);

        sink.failing = true;
        runner.tickOnce();
        sink.failing = false;
        runner.tickOnce();

        assertThat(runner.failed()).isEqualTo(2);
        assertThat(runner.published()).isEqualTo(2);
    }

    @Test
    void theScheduledRunPublishesAtTheConfiguredRateUntilStopped() {
        SimulatorConfig fast = new SimulatorConfig("tcp://x:1883", "", "", SimulatorConfig.derivedIds(1, 2), 20.0, 1,
                Scenario.NORMAL, 0, Duration.ZERO, Duration.ZERO, 2, 6, 2.5, 1.5, Duration.ZERO);
        Recorder sink = new Recorder();
        SimulatorRunner runner = runner(fast, sink);

        runner.start();
        assertThatThrownBy(runner::start).isInstanceOf(IllegalStateException.class);
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> sink.sent.size() >= 20);
        runner.stop();
        int atStop = sink.sent.size();

        List<String> times = new ArrayList<>();
        sink.sent.stream().filter(s -> s.fridge().equals(fast.fridgeIds().get(0))).forEach(s -> times.add(s.payload()));
        assertThat(times).doesNotHaveDuplicates();
        assertThat(sink.sent).hasSize(atStop);
    }
}
