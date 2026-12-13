package ec.yawar.coldchain.infrastructure.mqtt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ec.yawar.coldchain.application.RawReading;
import ec.yawar.coldchain.application.ReadingIngestion;
import ec.yawar.coldchain.application.ReadingStreamUnavailableException;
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
    private final SimpleAcknowledgment ack = mock(SimpleAcknowledgment.class);
    private final MqttReadingHandler handler = new MqttReadingHandler(ingestion);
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
    void doesNotAcknowledgeWhenThePortRefusesTheReading() {
        doThrow(new ReadingStreamUnavailableException("kafka down", null)).when(ingestion).ingest(any());

        handler.handleMessage(message("yawar/coldchain/" + fridge + "/temp"));

        verify(ack, never()).acknowledge();
    }

    @Test
    void dropsAndAcknowledgesATopicWithoutAFridgeId() {
        handler.handleMessage(message("yawar/coldchain/not-a-uuid/temp"));

        verify(ingestion, never()).ingest(any());
        verify(ack).acknowledge();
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
