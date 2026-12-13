package ec.yawar.coldchain.simulator;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.SplittableRandom;

/**
 * The temperature a sensor reports at a given tick: a pure function of the seed, the fridge and the tick, so a test
 * (or a rerun) gets exactly the same readings whatever the order in which they are asked for. Time is virtual:
 * tick {@code n} is {@code start + n * period}, which also makes every timestamp distinct (the natural key of a
 * reading is fridge + time).
 */
public final class ReadingGenerator {

    private static final double NOISE_SIGMA = 0.1;
    private static final double NOISE_LIMIT = 0.3;

    private final SimulatorConfig config;
    private final Instant start;
    private final Duration period;

    public ReadingGenerator(SimulatorConfig config, Instant start) {
        this.config = config;
        this.start = start;
        this.period = config.period();
    }

    /** The moment tick {@code tick} stands for, at the precision of the database column. */
    public Instant timeOf(long tick) {
        return start.plusNanos(period.toNanos() * tick).truncatedTo(ChronoUnit.MICROS);
    }

    private Scenario scenarioOf(int fridgeIndex) {
        return fridgeIndex < config.scenarioFridges() ? config.scenario() : Scenario.NORMAL;
    }

    /** The temperature, or empty when the sensor is silent at that tick. */
    public Optional<Double> temperature(int fridgeIndex, long tick) {
        double elapsed = (double) (period.toNanos() * tick) / 1_000_000_000d;
        double startS = config.scenarioStart().toNanos() / 1e9;
        double durationS = config.scenarioDuration().toNanos() / 1e9;
        boolean inWindow = elapsed >= startS && elapsed < startS + durationS;
        double base = config.nominal() + noise(fridgeIndex, tick);
        return switch (scenarioOf(fridgeIndex)) {
            case NORMAL -> Optional.of(base);
            case SENSOR_SILENCE -> inWindow ? Optional.empty() : Optional.of(base);
            case EXCURSION -> Optional.of(inWindow
                    ? config.rangeMax() + config.excursionDelta() + Math.abs(noise(fridgeIndex, tick))
                    : base);
            case DOOR_OPEN -> {
                if (!inWindow) {
                    yield Optional.of(base);
                }
                // A triangle: up for the first half of the window, down for the second.
                double position = (elapsed - startS) / durationS;
                double rise = position < 0.5 ? position * 2 : (1 - position) * 2;
                yield Optional.of(base + rise * config.doorPeakDelta());
            }
        };
    }

    /** The message a sensor publishes, or empty when it is silent: {@code {"ts":"...","temperature":4.02}}. */
    public Optional<String> payload(int fridgeIndex, long tick) {
        return temperature(fridgeIndex, tick).map(t -> "{\"ts\":\"" + timeOf(tick) + "\",\"temperature\":"
                + String.format(Locale.ROOT, "%.2f", t) + "}");
    }

    /** A bounded gaussian noise, the same for the same (seed, fridge, tick). */
    private double noise(int fridgeIndex, long tick) {
        SplittableRandom random = new SplittableRandom(mix(config.seed(), fridgeIndex, tick));
        double u1 = 1 - random.nextDouble();
        double u2 = random.nextDouble();
        double gaussian = Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
        return Math.max(-NOISE_LIMIT, Math.min(NOISE_LIMIT, gaussian * NOISE_SIGMA));
    }

    private static long mix(long seed, int fridge, long tick) {
        long h = seed * 0x9E3779B97F4A7C15L + fridge * 0xC2B2AE3D27D4EB4FL + tick * 0x165667B19E3779F9L;
        h ^= h >>> 32;
        return h;
    }
}
