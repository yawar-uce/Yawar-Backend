package ec.yawar.coldchain.infrastructure.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ec.yawar.coldchain.application.InvalidReadingException;
import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingMetrics;
import ec.yawar.coldchain.application.ReadingIngestion;
import ec.yawar.coldchain.application.ReadingStreamUnavailableException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

class MqttReadingHandlerTest {

    private final ReadingIngestion ingestion = mock(ReadingIngestion.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SimpleAcknowledgment ack = mock(SimpleAcknowledgment.class);
    private final MqttReadingHandler handler = new MqttReadingHandler(ingestion, new ReadingMetrics(meters), meters,
            java.time.Duration.ofMillis(1), java.time.Duration.ofMillis(5));
    private final UUID fridge = UUID.randomUUID();

    private Message<byte[]> message(String topic) {
        return MessageBuilder.withPayload("{\"t\":4.1}".getBytes())
                .setHeader(MqttHeaders.RECEIVED_TOPIC, topic)
                .setHeader(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, ack)
                .build();
    }

    @Test
    void passesTheFridgeAndPayloadToThePortThenAcknowledges() {
        handler.handleMessage(message("yawar/coldchain/" + fridge + "/temp"));

        ArgumentCaptor<RawReading> reading = ArgumentCaptor.forClass(RawReading.class);
        verify(ingestion).ingest(reading.capture());
        assertThat(reading.getValue().fridgeId()).isEqualTo(fridge);
        assertThat(reading.getValue().payload()).isEqualTo("{\"t\":4.1}".getBytes());
        verify(ack).acknowledge();
    }

    @Test
    void holdsTheMessageAndRetriesUntilThePortAcceptsItThenAcknowledgesOnce() {
        doThrow(new ReadingStreamUnavailableException("kafka down", null))
                .doThrow(new ReadingStreamUnavailableException("kafka down", null))
                .doThrow(new ReadingStreamUnavailableException("kafka down", null)).doNothing()
                .when(ingestion).ingest(any());

        handler.handleMessage(message("yawar/coldchain/" + fridge + "/temp"));

        verify(ingestion, times(4)).ingest(any());
        verify(ack, times(1)).acknowledge();
        assertThat(handler.retrying()).isFalse();
        assertThat(meters.get("coldchain.ingest.publish.retries").counter().count()).isEqualTo(3.0);
    }

    @Test
    void neverAcknowledgesAndLeavesTheLoopWhenStopped() throws Exception {
        doThrow(new ReadingStreamUnavailableException("kafka down", null)).when(ingestion).ingest(any());
        java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean();
        Thread caller = new Thread(() -> {
            handler.handleMessage(message("yawar/coldchain/" + fridge + "/temp"));
            finished.set(true);
        });
        caller.start();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(handler::retrying);

        handler.stop();

        caller.join(5_000);
        assertThat(finished).isTrue();
        verify(ack, never()).acknowledge();
    }

    @Test
    void doesNotLoseTheMessageWhenTheAcknowledgementFails() {
        org.mockito.Mockito.doThrow(new IllegalStateException("connection lost")).when(ack).acknowledge();

        handler.handleMessage(message("yawar/coldchain/" + fridge + "/temp"));

        verify(ingestion).ingest(any());
    }

    @Test
    void dropsAndAcknowledgesATopicWithoutAFridgeId() {
        handler.handleMessage(message("yawar/coldchain/not-a-uuid/temp"));

        verify(ingestion, never()).ingest(any());
        verify(ack).acknowledge();
    }

    @Test
    void dropsAcknowledgesAndCountsAMalformedPayloadWithoutLoggingIt() {
        doThrow(new InvalidReadingException(InvalidReadingException.MALFORMED, "Malformed reading payload: fields"))
                .when(ingestion).ingest(any());

        handler.handleMessage(message("yawar/coldchain/" + fridge + "/temp"));

        verify(ack).acknowledge();
        assertThat(meters.get("coldchain.readings.rejected").tag("stage", "ingest")
                .tag("reason", "MALFORMED_PAYLOAD").counter().count()).isEqualTo(1.0);
    }

    @Test
    void countsATopicWithoutAFridgeId() {
        handler.handleMessage(message("yawar/coldchain/not-a-uuid/temp"));

        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "BAD_KEY").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void readsTheFridgeIdOnlyFromTheDocumentedTopic() {
        assertThat(MqttReadingHandler.fridgeIdOf("yawar/coldchain/" + fridge + "/temp")).isEqualTo(fridge);
        assertThat(MqttReadingHandler.fridgeIdOf("yawar/coldchain/" + fridge + "/humidity")).isNull();
        assertThat(MqttReadingHandler.fridgeIdOf("other/coldchain/" + fridge + "/temp")).isNull();
        assertThat(MqttReadingHandler.fridgeIdOf("yawar/coldchain/" + fridge + "/temp/extra")).isNull();
        assertThat(MqttReadingHandler.fridgeIdOf(null)).isNull();
    }
}
