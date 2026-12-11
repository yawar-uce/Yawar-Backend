package ec.yawar.coldchain.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SimulatorConfigTest {

    @Test
    void everyValueHasADefaultThatIsAQuietLocalRun() {
        SimulatorConfig config = SimulatorConfig.fromEnvironment(Map.of());

        assertThat(config.mqttUrl()).isEqualTo("tcp://localhost:1883");
        assertThat(config.fridgeIds()).hasSize(1);
        assertThat(config.scenario()).isEqualTo(Scenario.NORMAL);
        assertThat(config.readingsPerSecond()).isEqualTo(0.2);
        assertThat(config.period()).isEqualTo(Duration.ofSeconds(5));
        assertThat(config.nominal()).isEqualTo(4.0);
        assertThat(config.runFor()).isEqualTo(Duration.ZERO);
    }

    @Test
    void readsEveryVariable() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        SimulatorConfig config = SimulatorConfig.fromEnvironment(Map.ofEntries(
                Map.entry("MQTT_URL", "tcp://mosquitto:1883"), Map.entry("MQTT_USER", "sensor"),
                Map.entry("MQTT_PASSWORD", "pw"), Map.entry("SIMULATOR_FRIDGE_IDS", a + " , " + b),
                Map.entry("SIMULATOR_RATE", "5"), Map.entry("SIMULATOR_SEED", "7"),
                Map.entry("SIMULATOR_SCENARIO", "excursion"), Map.entry("SIMULATOR_SCENARIO_FRIDGES", "1"),
                Map.entry("SIMULATOR_SCENARIO_START_S", "10"), Map.entry("SIMULATOR_SCENARIO_DURATION_S", "60"),
                Map.entry("SIMULATOR_TEMP_MIN", "-40"), Map.entry("SIMULATOR_TEMP_MAX", "-18"),
                Map.entry("SIMULATOR_RUN_SECONDS", "90")));

        assertThat(config.fridgeIds()).isEqualTo(List.of(a, b));
        assertThat(config.mqttUser()).isEqualTo("sensor");
        assertThat(config.scenario()).isEqualTo(Scenario.EXCURSION);
        assertThat(config.scenarioFridges()).isEqualTo(1);
        assertThat(config.scenarioDuration()).isEqualTo(Duration.ofSeconds(60));
        assertThat(config.period()).isEqualTo(Duration.ofMillis(200));
        assertThat(config.nominal()).isEqualTo(-29.0);
        assertThat(config.runFor()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void aCountOfFridgesDerivesTheirIdsFromTheSeed() {
        SimulatorConfig config = SimulatorConfig.fromEnvironment(
                Map.of("SIMULATOR_FRIDGES", "4", "SIMULATOR_SEED", "9"));

        assertThat(config.fridgeIds()).isEqualTo(SimulatorConfig.derivedIds(9, 4));
        assertThat(config.scenarioFridges()).isEqualTo(4);
    }

    @Test
    void runsOnlyInAnAllowlistOfEnvironmentsAndInQaOnlyWhenAskedTo() {
        for (String allowed : new String[] {"dev", "local", "test", "ci", "DEV"}) {
            assertThat(SimulatorConfig.fromEnvironment(Map.of("YAWAR_ENV", allowed))).isNotNull();
        }
        assertThat(SimulatorConfig.fromEnvironment(Map.of())).as("unset means dev").isNotNull();
        // Everything else is refused, not only "production": a staging name, a typo, an empty value.
        for (String refused : new String[] {"production", "prod", "staging", "dve", ""}) {
            assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("YAWAR_ENV", refused)))
                    .as(refused).isInstanceOf(IllegalStateException.class).hasMessageContaining("YAWAR_ENV");
        }
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("YAWAR_ENV", "qa")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("SIMULATOR_ALLOW_QA");
        assertThat(SimulatorConfig.fromEnvironment(Map.of("YAWAR_ENV", "qa", "SIMULATOR_ALLOW_QA", "true")))
                .isNotNull();
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(
                Map.of("YAWAR_ENV", "production", "SIMULATOR_ALLOW_QA", "true")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesValuesThatAreOutOfBounds() {
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_RATE", "0")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_RATE", "21")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_FRIDGES", "501")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_FRIDGES", "0")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(
                Map.of("SIMULATOR_TEMP_MIN", "6", "SIMULATOR_TEMP_MAX", "2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_SCENARIO_FRIDGES", "3")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_SCENARIO_START_S", "-1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_RATE", "fast")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SIMULATOR_RATE");
        assertThatThrownBy(() -> SimulatorConfig.fromEnvironment(Map.of("SIMULATOR_SCENARIO", "FIRE")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
