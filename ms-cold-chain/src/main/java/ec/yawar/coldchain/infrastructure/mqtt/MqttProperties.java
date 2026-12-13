package ec.yawar.coldchain.infrastructure.mqtt;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Inbound MQTT connection of the ingestor (C-09: MQTT is only for sensors). Every value has an environment variable in
 * {@code application.yml}; the password is never given a default.
 *
 * @param enabled           false skips the subscription (tests, or a pod that should not ingest)
 * @param serverUri         {@code tcp://host:1883}; Mosquitto is reachable only inside the cluster (ADR-049)
 * @param username          the ingestor's own broker account (one account per client)
 * @param password          its password, from the environment or a Secret
 * @param clientId          fixed on purpose: the persistent session (cleanStart=false) belongs to this id, so a
 *                          restarted pod gets back the messages the broker kept for it. Two replicas must not share
 *                          it (the broker would disconnect one): run one replica, or give each its own id
 * @param sharedGroup       shared-subscription group: {@code $share/<group>/<topicFilter>}
 * @param topicFilter       {@code yawar/coldchain/+/temp}, where {@code +} is the fridge id
 * @param qos               1: at least once; the message is acknowledged after the handler returns
 * @param sessionExpiry     how long the broker keeps the session (and its queued QoS 1 messages) while the ingestor is away
 * @param keepAlive         MQTT keep-alive
 * @param connectionTimeout timeout of one connection attempt
 * @param receiveMaximum    QoS 1 messages the broker may have in flight to this client without an acknowledgement:
 *                          the bound of the backpressure when the handler is slow or stopped
 */
@ConfigurationProperties("yawar.coldchain.mqtt")
public record MqttProperties(
        boolean enabled,
        String serverUri,
        String username,
        String password,
        String clientId,
        String sharedGroup,
        String topicFilter,
        int qos,
        Duration sessionExpiry,
        Duration keepAlive,
        Duration connectionTimeout,
        int receiveMaximum) {

    /** The subscription as sent to the broker: shared, so replicas split the readings instead of duplicating them. */
    public String subscriptionFilter() {
        return "$share/" + sharedGroup + "/" + topicFilter;
    }
}
