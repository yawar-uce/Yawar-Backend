package ec.yawar.coldchain.simulator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

/**
 * Everything the simulator is told, from environment variables (nothing is written in the repository, the broker
 * password comes only from {@code MQTT_PASSWORD}).
 *
 * @param mqttUrl          broker, e.g. {@code tcp://mosquitto:1883}
 * @param mqttUser         the sensor account (it may only write {@code yawar/coldchain/+/temp})
 * @param mqttPassword     its password
 * @param fridgeIds        the sensors: the ids of registered fridges, or ids derived from the seed
 * @param readingsPerSecond readings per second of each fridge (0.2 is one every 5 seconds)
 * @param seed             same seed, same readings
 * @param scenario         what the affected fridges do
 * @param scenarioFridges  how many of the first fridges follow the scenario (the others stay NORMAL)
 * @param scenarioStart    when the window starts, counted from the start of the run
 * @param scenarioDuration how long it lasts
 * @param rangeMin         lowest acceptable temperature of the simulated fridges
 * @param rangeMax         highest acceptable temperature
 * @param excursionDelta   degrees above the range maximum during an EXCURSION
 * @param doorPeakDelta    degrees above the nominal temperature at the peak of DOOR_OPEN
 * @param runFor           stop after this time; zero runs until stopped
 */
public record SimulatorConfig(
        String mqttUrl,
        String mqttUser,
        String mqttPassword,
        List<UUID> fridgeIds,
        double readingsPerSecond,
        long seed,
        Scenario scenario,
        int scenarioFridges,
        Duration scenarioStart,
        Duration scenarioDuration,
        double rangeMin,
        double rangeMax,
        double excursionDelta,
        double doorPeakDelta,
        Duration runFor) {

    public static final double MAX_RATE = 20;
    public static final int MAX_FRIDGES = 500;

    public SimulatorConfig {
        if (fridgeIds.isEmpty() || fridgeIds.size() > MAX_FRIDGES) {
            throw new IllegalArgumentException("between 1 and " + MAX_FRIDGES + " fridges are needed");
        }
        if (!(readingsPerSecond > 0) || readingsPerSecond > MAX_RATE) {
            throw new IllegalArgumentException("SIMULATOR_RATE must be above 0 and at most " + MAX_RATE);
        }
        if (!(rangeMin < rangeMax)) {
            throw new IllegalArgumentException("SIMULATOR_TEMP_MIN must be below SIMULATOR_TEMP_MAX");
        }
        if (scenarioFridges < 0 || scenarioFridges > fridgeIds.size()) {
            throw new IllegalArgumentException("SIMULATOR_SCENARIO_FRIDGES must be between 0 and the number of fridges");
        }
        if (scenarioStart.isNegative() || scenarioDuration.isNegative() || runFor.isNegative()) {
            throw new IllegalArgumentException("durations cannot be negative");
        }
        fridgeIds = List.copyOf(fridgeIds);
    }

    public double nominal() {
        return (rangeMin + rangeMax) / 2;
    }

    public Duration period() {
        return Duration.ofNanos(Math.round(1_000_000_000 / readingsPerSecond));
    }

    /** The ids a run with {@code count} fridges and this seed uses: the same every time, so a test can register them. */
    public static List<UUID> derivedIds(long seed, int count) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(UUID.nameUUIDFromBytes(("yawar-coldchain-simulator/" + seed + "/" + i)
                    .getBytes(StandardCharsets.UTF_8)));
        }
        return ids;
    }

    /** Environments where the simulator may run without a flag: an allowlist, so a new or misspelled name is refused. */
    static final java.util.Set<String> ALLOWED_ENVIRONMENTS = java.util.Set.of("dev", "local", "test", "ci");

    /**
     * Reads the environment. The simulator is for local and test use: {@code YAWAR_ENV} must be one of
     * {@link #ALLOWED_ENVIRONMENTS} (an unset one means {@code dev}), {@code qa} also needs
     * {@code SIMULATOR_ALLOW_QA=true}, and anything else (production, a staging name, a typo) is refused. The chart
     * keeps it disabled and refuses to render it in production.
     */
    public static SimulatorConfig fromEnvironment(Map<String, String> env) {
        String yawarEnv = env.getOrDefault("YAWAR_ENV", "dev").strip().toLowerCase(java.util.Locale.ROOT);
        boolean qaAllowed = "qa".equals(yawarEnv) && "true".equalsIgnoreCase(env.get("SIMULATOR_ALLOW_QA"));
        if (!ALLOWED_ENVIRONMENTS.contains(yawarEnv) && !qaAllowed) {
            throw new IllegalStateException("the sensor simulator runs only in " + ALLOWED_ENVIRONMENTS
                    + ", or in qa with SIMULATOR_ALLOW_QA=true; YAWAR_ENV is not one of them");
        }
        long seed = number(env, "SIMULATOR_SEED", 42L, Long::parseLong);
        List<UUID> ids;
        String explicit = env.get("SIMULATOR_FRIDGE_IDS");
        if (explicit != null && !explicit.isBlank()) {
            ids = new ArrayList<>();
            for (String id : explicit.split(",")) {
                ids.add(UUID.fromString(id.strip()));
            }
        } else {
            ids = derivedIds(seed, number(env, "SIMULATOR_FRIDGES", 1, Integer::parseInt));
        }
        return new SimulatorConfig(
                env.getOrDefault("MQTT_URL", "tcp://localhost:1883"),
                env.getOrDefault("MQTT_USER", ""),
                env.getOrDefault("MQTT_PASSWORD", ""),
                ids,
                number(env, "SIMULATOR_RATE", 0.2, Double::parseDouble),
                seed,
                Scenario.valueOf(env.getOrDefault("SIMULATOR_SCENARIO", "NORMAL").toUpperCase()),
                number(env, "SIMULATOR_SCENARIO_FRIDGES", ids.size(), Integer::parseInt),
                Duration.ofSeconds(number(env, "SIMULATOR_SCENARIO_START_S", 30L, Long::parseLong)),
                Duration.ofSeconds(number(env, "SIMULATOR_SCENARIO_DURATION_S", 120L, Long::parseLong)),
                number(env, "SIMULATOR_TEMP_MIN", 2.0, Double::parseDouble),
                number(env, "SIMULATOR_TEMP_MAX", 6.0, Double::parseDouble),
                number(env, "SIMULATOR_EXCURSION_DELTA", 2.5, Double::parseDouble),
                number(env, "SIMULATOR_DOOR_PEAK_DELTA", 1.5, Double::parseDouble),
                Duration.ofSeconds(number(env, "SIMULATOR_RUN_SECONDS", 0L, Long::parseLong)));
    }

    private static <T> T number(Map<String, String> env, String name, T fallback,
            java.util.function.Function<String, T> parse) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return parse.apply(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " is not a number");
        }
    }
}
