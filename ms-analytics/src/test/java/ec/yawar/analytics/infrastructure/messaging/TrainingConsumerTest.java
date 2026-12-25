package ec.yawar.analytics.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.TrainingService;
import ec.yawar.analytics.application.publication.PublicationRelay;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TrainingConsumerTest {

    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");

    private final EnvelopeCodec codec = new EnvelopeCodec(JsonMapper.builder().build());
    private final TrainingService training = mock(TrainingService.class);
    private final List<String> putAside = new ArrayList<>();
    private boolean deadLettersWork = true;
    private final DeadLetters deadLetters = (message, why) -> {
        putAside.add(why);
        return deadLettersWork;
    };
    private final PublicationRelay relay = mock(PublicationRelay.class);
    private final TrainingConsumer consumer = new TrainingConsumer(training, codec, deadLetters, relay);

    private Message command(String runId) {
        ObjectNode payload = codec.mapper().createObjectNode();
        payload.put("runId", runId);
        payload.put("dataset", "DEMO");
        payload.put("trigger", "MANUAL");
        return new Message(codec.write(new Envelope(RUN, "analytics.train", RUN.toString(), 1,
                Instant.parse("2090-03-04T15:00:00Z"), 1, RUN.toString(), null, null, "ms-analytics", payload)),
                new MessageProperties());
    }

    @Test
    void aTrainingCommandRunsThatRun() {
        when(training.run(RUN)).thenReturn(true);

        consumer.onMessage(command(RUN.toString()));

        verify(training).run(RUN);
        assertThat(putAside).isEmpty();
    }

    @Test
    void afterATrainingWhatItLeftToPublishGoesOutAtOnce() {
        when(training.run(RUN)).thenReturn(true);

        consumer.onMessage(command(RUN.toString()));

        InOrder order = inOrder(training, relay);
        order.verify(training).run(RUN);
        order.verify(relay).relay();
    }

    @Test
    void whenTheRelayCannotRunNowTheTrainingIsStillDoneWith() {
        when(training.run(RUN)).thenReturn(true);
        when(relay.relay()).thenThrow(new AnalyticsUnavailableException("down", null));

        assertThatCode(() -> consumer.onMessage(command(RUN.toString()))).doesNotThrowAnyException();

        verify(relay).relay();
        assertThat(putAside).isEmpty();
    }

    @Test
    void aTrainingThatMustComeBackOrAMessageThatIsNotOneRunsNoRelay() {
        when(training.run(RUN)).thenReturn(true, false);
        consumer.onMessage(command(RUN.toString()));
        verify(relay).relay();

        assertThatThrownBy(() -> consumer.onMessage(command(RUN.toString())))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        consumer.onMessage(command("not-a-uuid"));

        verify(relay).relay();
    }

    @Test
    void whenTheStateOfTheRunCouldNotBeReadOrWrittenTheMessageIsRejectedToComeBackLater() {
        when(training.run(RUN)).thenReturn(false);

        assertThatThrownBy(() -> consumer.onMessage(command(RUN.toString())))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(putAside).as("it is not a bad message").isEmpty();
    }

    @Test
    void aMessageThatIsNotATrainingGoesToTheDeadLetterQueueAndNothingRuns() {
        Message notAnEnvelope = new Message("{\"hello\":1}".getBytes(StandardCharsets.UTF_8), new MessageProperties());

        assertThatCode(() -> consumer.onMessage(notAnEnvelope)).doesNotThrowAnyException();
        assertThatCode(() -> consumer.onMessage(command("not-a-uuid"))).doesNotThrowAnyException();

        assertThat(putAside).containsExactly("not a training command", "not a training command");
        verify(training, never()).run(any());
    }

    @Test
    void ifItCannotEvenBePutAsideItIsRejectedAndComesBack() {
        deadLettersWork = false;

        assertThatThrownBy(() -> consumer.onMessage(command("not-a-uuid")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(putAside).hasSize(1);
        verify(training, never()).run(any());
    }
}
