package ec.yawar.analytics.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.rabbitmq.client.Channel;
import ec.yawar.analytics.application.ingest.EventSink;
import ec.yawar.analytics.application.ingest.StoreUnavailableException;
import ec.yawar.analytics.domain.event.IncomingEvent;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BatchHandlerTest {

    private static final Instant AT = Instant.parse("2090-03-04T15:00:00Z");
    private static final Duration RETRY = Duration.ofSeconds(7);

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final EnvelopeCodec codec = new EnvelopeCodec(mapper);
    private final Channel channel = mock(Channel.class);
    private final List<List<IncomingEvent>> batches = new ArrayList<>();
    private final Map<Message, String> aside = new LinkedHashMap<>();
    private final List<Duration> pauses = new ArrayList<>();
    private boolean deadLettersWork = true;
    private int channelCallsWhenTheSinkWasCalled = -1;
    private long tag = 10;

    private final BatchHandler handler = new BatchHandler(codec,
            new IngestionProperties(500, Duration.ofSeconds(1), RETRY, Duration.ofSeconds(5)),
            (message, why) -> {
                aside.put(message, why);
                return deadLettersWork;
            },
            pauses::add);

    @Test
    void everyEventReachesTheSinkInItsOrderAndOnlyThenTheBatchIsAcknowledged() throws IOException {
        Envelope first = envelope("u-1");
        Envelope second = envelope("u-2");
        Envelope third = envelope("u-3");

        handler.handle(sink(batch -> List.of()), List.of(message(first), message(second), message(third)), channel);

        assertThat(batches).hasSize(1);
        assertThat(batches.get(0)).extracting(IncomingEvent::eventId)
                .containsExactly(first.eventId(), second.eventId(), third.eventId());
        assertThat(channelCallsWhenTheSinkWasCalled).as("nothing was said to the broker before the sink").isZero();
        verify(channel).basicAck(13, true);
        verifyNoMoreInteractions(channel);
        assertThat(aside).isEmpty();
        assertThat(pauses).isEmpty();
    }

    @Test
    void anEventCarriesItsEnvelopeAndItsPayloadAsPlainValues() {
        UUID id = UUID.randomUUID();
        JsonNode payload = mapper.readTree("{\"unitId\":\"u-1\",\"quantity\":2,\"ok\":true,\"none\":null,"
                + "\"units\":[{\"unitId\":\"u-2\"}],\"unitIds\":[\"a\",\"b\"]}");
        Envelope envelope = new Envelope(id, "inventory.units.reserved", "r-1", 9, AT, 2, "corr-9", "cause-1",
                "00-trace", "ms-inventory", payload);

        handler.handle(sink(batch -> List.of()), List.of(message(envelope)), channel);

        assertThat(batches).hasSize(1);
        IncomingEvent event = batches.get(0).get(0);
        assertThat(event.eventId()).isEqualTo(id);
        assertThat(event.eventType()).isEqualTo("inventory.units.reserved");
        assertThat(event.producer()).isEqualTo("ms-inventory");
        assertThat(event.aggregateId()).isEqualTo("r-1");
        assertThat(event.aggregateVersion()).isEqualTo(9);
        assertThat(event.occurredAt()).isEqualTo(AT);
        assertThat(event.schemaVersion()).isEqualTo(2);
        assertThat(event.correlationId()).isEqualTo("corr-9");
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("unitId", "u-1");
        expected.put("quantity", 2);
        expected.put("ok", true);
        expected.put("none", null);
        expected.put("units", List.of(Map.of("unitId", "u-2")));
        expected.put("unitIds", List.of("a", "b"));
        assertThat(event.payload()).isEqualTo(expected);
    }

    @Test
    void aPayloadThatIsNotAnObjectIsAnEventWithoutMembers() {
        Envelope envelope = new Envelope(UUID.randomUUID(), "inventory.unit.expired", "u-1", 1, AT, 1, "corr-1", null,
                null, "ms-inventory", mapper.readTree("[1,2,3]"));

        handler.handle(sink(batch -> List.of()), List.of(message(envelope)), channel);

        assertThat(batches).hasSize(1);
        assertThat(batches.get(0).get(0).payload()).isEmpty();
        assertThat(aside).isEmpty();
    }

    @Test
    void whatIsNotAnEnvelopeIsPutAsideAloneAndTheRestGoesOn() throws IOException {
        Envelope first = envelope("u-1");
        Envelope last = envelope("u-2");
        Message notJson = raw("secret words that are not JSON");
        Message notAnEnvelope = raw("{\"donorId\":\"someone\"}");

        handler.handle(sink(batch -> List.of()), List.of(message(first), notJson, notAnEnvelope, message(last)), channel);

        assertThat(batches).hasSize(1);
        assertThat(batches.get(0)).extracting(IncomingEvent::eventId).containsExactly(first.eventId(), last.eventId());
        assertThat(aside.keySet()).containsExactly(notJson, notAnEnvelope);
        assertThat(aside.values()).allSatisfy(why -> assertThat(why).startsWith("not a Yawar envelope")
                .doesNotContain("secret").doesNotContain("someone"));
        verify(channel).basicAck(14, true);
        verifyNoMoreInteractions(channel);
    }

    @Test
    void aBatchWithNothingButPoisonIsPutAsideAndAcknowledgedWithoutCallingTheSink() throws IOException {
        Message notJson = raw("nothing");

        handler.handle(sink(batch -> List.of()), List.of(notJson), channel);

        assertThat(batches).isEmpty();
        assertThat(aside.keySet()).containsExactly(notJson);
        verify(channel).basicAck(11, true);
    }

    @Test
    void whatTheSinkGivesBackIsPutAsideAlone() throws IOException {
        Message first = message(envelope("u-1"));
        Message refused = message(envelope("u-2"));
        Message last = message(envelope("u-3"));

        handler.handle(sink(batch -> List.of(batch.get(1))), List.of(first, refused, last), channel);

        assertThat(aside.keySet()).containsExactly(refused);
        assertThat(aside.get(refused)).isEqualTo("the history cannot hold this event");
        verify(channel).basicAck(13, true);
        verifyNoMoreInteractions(channel);
    }

    @Test
    void whenTheStoreIsNotAvailableTheWholeBatchGoesBackAndTheReaderWaits() throws IOException {
        EventSink down = sink(batch -> {
            throw new StoreUnavailableException("down", null);
        });

        handler.handle(down, List.of(message(envelope("u-1")), raw("poison"), message(envelope("u-2"))), channel);

        verify(channel).basicNack(13, true, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        assertThat(pauses).containsExactly(RETRY);
        assertThat(aside).as("nothing is put aside while nothing can be said about the batch").isEmpty();
    }

    @Test
    void whenAMessageCannotBePutAsideNothingIsAcknowledgedAndTheBatchGoesBack() throws IOException {
        deadLettersWork = false;

        handler.handle(sink(batch -> List.of()), List.of(message(envelope("u-1")), raw("poison")), channel);

        verify(channel).basicNack(12, true, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        assertThat(pauses).containsExactly(RETRY);
    }

    @Test
    void aFailureNobodyExpectedPutsAsideOnlyTheEventThatCausesIt() throws IOException {
        Envelope good = envelope("u-1");
        Envelope cursed = envelope("u-2");
        Envelope alsoGood = envelope("u-3");
        Message cursedMessage = message(cursed);
        EventSink sink = sink(batch -> {
            if (batch.stream().anyMatch(event -> event.eventId().equals(cursed.eventId()))) {
                throw new IllegalStateException("a bug");
            }
            return List.of();
        });

        handler.handle(sink, List.of(message(good), cursedMessage, message(alsoGood)), channel);

        assertThat(batches).extracting(List::size).as("the batch, then one by one").containsExactly(3, 1, 1, 1);
        assertThat(aside.keySet()).containsExactly(cursedMessage);
        verify(channel).basicAck(13, true);
        verifyNoMoreInteractions(channel);
        assertThat(pauses).isEmpty();
    }

    @Test
    void whenTheStoreGoesAwayWhileLookingForTheFailingEventTheBatchGoesBack() throws IOException {
        EventSink sink = sink(batch -> {
            if (batch.size() > 1) {
                throw new IllegalStateException("a bug");
            }
            throw new StoreUnavailableException("down", null);
        });

        handler.handle(sink, List.of(message(envelope("u-1")), message(envelope("u-2"))), channel);

        verify(channel).basicNack(12, true, true);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        assertThat(aside).isEmpty();
        assertThat(pauses).containsExactly(RETRY);
    }

    @Test
    void aChannelThatFailsOnTheAcknowledgementLetsTheReaderKnow() throws IOException {
        doThrow(new IOException("closed")).when(channel).basicAck(anyLong(), anyBoolean());

        assertThatThrownBy(() -> handler.handle(sink(batch -> List.of()), List.of(message(envelope("u-1"))), channel))
                .isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void aWaitThatIsInterruptedKeepsTheInterruptionForWhoeverStopsTheReader() {
        BatchHandler stopping = new BatchHandler(codec,
                new IngestionProperties(500, Duration.ofSeconds(1), RETRY, Duration.ofSeconds(5)),
                (message, why) -> true,
                time -> {
                    throw new InterruptedException("stopping");
                });
        EventSink down = sink(batch -> {
            throw new StoreUnavailableException("down", null);
        });

        stopping.handle(down, List.of(message(envelope("u-1"))), channel);

        assertThat(Thread.interrupted()).as("the interruption is still there, and is cleared by this check").isTrue();
    }

    @Test
    void anEmptyBatchSaysNothingToAnybody() {
        handler.handle(sink(batch -> List.of()), List.of(), channel);

        assertThat(batches).isEmpty();
        verifyNoInteractions(channel);
    }

    private EventSink sink(Function<List<IncomingEvent>, List<IncomingEvent>> answer) {
        return batch -> {
            if (channelCallsWhenTheSinkWasCalled < 0) {
                channelCallsWhenTheSinkWasCalled = mockingDetails(channel).getInvocations().size();
            }
            batches.add(List.copyOf(batch));
            return answer.apply(batch);
        };
    }

    private Envelope envelope(String unitId) {
        return new Envelope(UUID.randomUUID(), "inventory.unit.expired", unitId, 1, AT, 1, "corr-1", null, null,
                "ms-inventory", mapper.createObjectNode().put("unitId", unitId));
    }

    private Message message(Envelope envelope) {
        return raw(new String(codec.write(envelope), StandardCharsets.UTF_8));
    }

    private Message raw(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setDeliveryTag(++tag);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}
