package ec.yawar.e2e;

import java.net.URI;
import java.util.Locale;
import java.util.Map;

/**
 * Where the cold-chain pieces are, besides the gateway: the MQTT broker the sensors publish to, the RabbitMQ management
 * API where the tests listen for the events, and Mailpit (optional). Everything comes from the environment, which
 * {@code make e2e} fills from {@code deploy/local/.env}; nothing here is a credential of its own.
 *
 * <p>Neither the sensor password nor the broker password is ever printed ({@link #toString()}).
 */
record ColdChainConfig(String mqttHost, int mqttPort, String mqttUser, String mqttPassword,
                       String rabbitUrl, String rabbitVhost, String rabbitUser, String rabbitPassword,
                       String mailpitUrl, boolean required, boolean requireAlertMail) {

    static ColdChainConfig fromEnvironment() {
        return from(System.getenv());
    }

    /**
     * The sensor and the management credentials are required; the other values default to the local compose ports.
     * The vhost follows the realm ({@code yawar-dev} or {@code yawar-qa}) unless {@code E2E_RABBITMQ_VHOST} says
     * otherwise. A Mailpit URL of {@code none} switches the mail leg off.
     */
    static ColdChainConfig from(Map<String, String> env) {
        String realm = env.getOrDefault("REALM", "yawar-dev");
        String mqttUrl = env.getOrDefault("MQTT_URL", "tcp://localhost:" + env.getOrDefault("MQTT_PORT", "1883"));
        URI mqtt = URI.create(mqttUrl);
        if (mqtt.getHost() == null || mqtt.getPort() < 0 || !"tcp".equals(mqtt.getScheme())) {
            throw new IllegalStateException("MQTT_URL '" + mqttUrl + "' must look like tcp://host:port");
        }
        String mailpit = env.getOrDefault("MAILPIT_URL", "http://localhost:" + env.getOrDefault("MAILPIT_UI_PORT", "8025"));
        return new ColdChainConfig(
                mqtt.getHost().toLowerCase(Locale.ROOT), mqtt.getPort(),
                env.getOrDefault("MQTT_SENSOR_USER", "sensor"), required(env, "MQTT_SENSOR_PASSWORD"),
                trimSlash(env.getOrDefault("RABBITMQ_MGMT_URL",
                        "http://localhost:" + env.getOrDefault("RABBITMQ_UI_PORT", "15672"))),
                env.getOrDefault("E2E_RABBITMQ_VHOST", "yawar-qa".equals(realm) ? "yawar-qa" : "yawar-dev"),
                env.getOrDefault("RABBITMQ_USER", "yawar"), required(env, "RABBITMQ_PASSWORD"),
                "none".equalsIgnoreCase(mailpit) ? null : trimSlash(mailpit),
                "true".equals(env.get("E2E_REQUIRE_COLDCHAIN")),
                "true".equals(env.get("E2E_REQUIRE_ALERT_MAIL")));
    }

    String mqttUrl() {
        return "tcp://" + mqttHost + ":" + mqttPort;
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is not set: export it from deploy/local/.env (make e2e does it)");
        }
        return value;
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    @Override
    public String toString() {
        return "ColdChainConfig[mqtt=" + mqttUrl() + ", rabbit=" + rabbitUrl + " vhost " + rabbitVhost
                + ", mailpit=" + mailpitUrl + ", required=" + required + "]";
    }
}
