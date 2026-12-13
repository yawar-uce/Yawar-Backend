package ec.yawar.coldchain.infrastructure.mqtt;

import ec.yawar.coldchain.application.ReadingIngestion;
import ec.yawar.coldchain.application.ReadingMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.common.MqttSubscription;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.integration.mqtt.inbound.Mqttv5PahoMessageDrivenChannelAdapter;
import org.springframework.messaging.MessageChannel;

/**
 * The MQTT side of the ingestor (MQTT 5 over Eclipse Paho, through Spring Integration): a persistent session with a
 * shared subscription to {@code yawar/coldchain/+/temp} at QoS 1, manual acknowledgements, automatic reconnection.
 * Messages go to {@link MqttReadingHandler}, which calls the {@link ReadingIngestion} port.
 */
@Configuration(proxyBeanMethods = false)
@EnableIntegration                   // Spring Integration infrastructure (no Boot starter: this adapter is all that uses it)
@EnableConfigurationProperties(MqttProperties.class)
@ConditionalOnProperty(prefix = "yawar.coldchain.mqtt", name = "enabled", havingValue = "true")
class MqttIngestConfig {

    @Bean
    MqttReadingHandler mqttReadingHandler(ReadingIngestion ingestion, ReadingMetrics metrics, MeterRegistry meters,
            MqttProperties p) {
        return new MqttReadingHandler(ingestion, metrics, meters, p.publishRetryInitial(), p.publishRetryMax());
    }

    @Bean
    MessageChannel mqttReadingsChannel(MqttReadingHandler handler) {
        DirectChannel channel = new DirectChannel();
        channel.subscribe(handler);
        return channel;
    }

    /** Not part of readiness: a Kafka outage must not take the pod out of the Service (see application.yml). */
    @Bean
    IngestHealthIndicator ingestHealthIndicator(MqttReadingHandler handler) {
        return new IngestHealthIndicator(handler);
    }

    @Bean
    Mqttv5PahoMessageDrivenChannelAdapter mqttReadingsAdapter(MqttProperties p, MessageChannel mqttReadingsChannel) {
        MqttConnectionOptions options = new MqttConnectionOptions();
        options.setServerURIs(new String[] {p.serverUri()});
        if (p.username() != null && !p.username().isBlank()) {
            options.setUserName(p.username());
            options.setPassword(p.password() == null ? new byte[0] : p.password().getBytes(StandardCharsets.UTF_8));
        }
        // Persistent session: cleanStart=false and a session expiry, so QoS 1 messages published while the ingestor
        // is away are kept by the broker and delivered when it reconnects with the same client id.
        options.setCleanStart(false);
        options.setSessionExpiryInterval(p.sessionExpiry().toSeconds());
        options.setAutomaticReconnect(true);
        options.setAutomaticReconnectDelay(1, 30);
        options.setKeepAliveInterval((int) p.keepAlive().toSeconds());
        options.setConnectionTimeout((int) p.connectionTimeout().toSeconds());
        options.setReceiveMaximum(p.receiveMaximum());

        MqttSubscription subscription = new MqttSubscription(p.subscriptionFilter(), p.qos());
        Mqttv5PahoMessageDrivenChannelAdapter adapter =
                new Mqttv5PahoMessageDrivenChannelAdapter(options, p.clientId(), subscription);
        adapter.setPayloadType(byte[].class);
        adapter.setManualAcks(true);
        adapter.setOutputChannel(mqttReadingsChannel);
        return adapter;
    }
}
