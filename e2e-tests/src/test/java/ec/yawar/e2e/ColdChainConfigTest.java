package ec.yawar.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** How the cold-chain tests read their environment. No stack needed. */
class ColdChainConfigTest {

    private static Map<String, String> env(String... kv) {
        Map<String, String> env = new HashMap<>(Map.of("MQTT_SENSOR_PASSWORD", "sensor-secret",
                "RABBITMQ_PASSWORD", "rabbit-secret"));
        for (int i = 0; i < kv.length; i += 2) {
            env.put(kv[i], kv[i + 1]);
        }
        return env;
    }

    @Test
    void defaults_areTheLocalComposePorts() {
        ColdChainConfig c = ColdChainConfig.from(env());
        assertThat(c.mqttUrl()).isEqualTo("tcp://localhost:1883");
        assertThat(c.mqttUser()).isEqualTo("sensor");
        assertThat(c.rabbitUrl()).isEqualTo("http://localhost:15672");
        assertThat(c.rabbitVhost()).isEqualTo("yawar-dev");
        assertThat(c.rabbitUser()).isEqualTo("yawar");
        assertThat(c.mailpitUrl()).isEqualTo("http://localhost:8025");
        assertThat(c.required()).isFalse();
        assertThat(c.requireAlertMail()).isFalse();
    }

    @Test
    void ports_followTheComposeVariables() {
        ColdChainConfig c = ColdChainConfig.from(env("MQTT_PORT", "11883", "RABBITMQ_UI_PORT", "25672",
                "MAILPIT_UI_PORT", "18025"));
        assertThat(c.mqttUrl()).isEqualTo("tcp://localhost:11883");
        assertThat(c.rabbitUrl()).isEqualTo("http://localhost:25672");
        assertThat(c.mailpitUrl()).isEqualTo("http://localhost:18025");
    }

    @Test
    void vhostFollowsTheRealm_unlessOverridden() {
        assertThat(ColdChainConfig.from(env("REALM", "yawar-qa")).rabbitVhost()).isEqualTo("yawar-qa");
        assertThat(ColdChainConfig.from(env("REALM", "yawar-qa", "E2E_RABBITMQ_VHOST", "other")).rabbitVhost())
                .isEqualTo("other");
    }

    @Test
    void mailpitNone_switchesTheMailLegOff() {
        assertThat(ColdChainConfig.from(env("MAILPIT_URL", "none")).mailpitUrl()).isNull();
    }

    @Test
    void requirementFlags_areExplicitTrueOnly() {
        ColdChainConfig c = ColdChainConfig.from(env("E2E_REQUIRE_COLDCHAIN", "true", "E2E_REQUIRE_ALERT_MAIL", "true"));
        assertThat(c.required()).isTrue();
        assertThat(c.requireAlertMail()).isTrue();
        assertThat(ColdChainConfig.from(env("E2E_REQUIRE_COLDCHAIN", "yes")).required()).isFalse();
    }

    @Test
    void missingCredentials_areRefusedWithTheNameOfTheVariable() {
        Map<String, String> noSensor = env();
        noSensor.remove("MQTT_SENSOR_PASSWORD");
        assertThatThrownBy(() -> ColdChainConfig.from(noSensor)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MQTT_SENSOR_PASSWORD");
        Map<String, String> noRabbit = env("RABBITMQ_PASSWORD", " ");
        assertThatThrownBy(() -> ColdChainConfig.from(noRabbit)).hasMessageContaining("RABBITMQ_PASSWORD");
    }

    @Test
    void badMqttUrl_isRefused() {
        assertThatThrownBy(() -> ColdChainConfig.from(env("MQTT_URL", "ssl://broker:8883")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("tcp://host:port");
        assertThatThrownBy(() -> ColdChainConfig.from(env("MQTT_URL", "tcp://broker")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void toString_neverShowsAPassword() {
        assertThat(ColdChainConfig.from(env()).toString()).doesNotContain("sensor-secret").doesNotContain("rabbit-secret");
    }
}
