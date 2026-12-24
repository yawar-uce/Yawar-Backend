package ec.yawar.notifications.infrastructure.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.Calls;
import ec.yawar.notifications.FakeTelegram;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class TelegramChannelTest {

    private final FakeTelegram telegram = new FakeTelegram();
    private final ExternalCallExecutor calls = Calls.within(Duration.ofSeconds(5));
    private final TelegramChannel channel = channel(telegram.url(), calls);

    @Test
    void theTitleGoesFirst() {
        assertThat(channel.channel()).isEqualTo(Channel.TELEGRAM);
        assertThat(channel.send("42", "Tu cita", "Te esperamos.")).isEqualTo(Outcome.sent());
        assertThat(telegram.sentTo("42")).extracting(FakeTelegram.Sent::text).containsExactly("Tu cita\n\nTe esperamos.");
    }

    @Test
    void eachAnswerIsUnderstood() {
        assertThat(answer(429, "{\"parameters\":{\"retry_after\":7}}")).isEqualTo(Outcome.slowDown(Duration.ofSeconds(7)));
        assertThat(answer(403, "{}")).isEqualTo(Outcome.refused("BLOCKED"));
        assertThat(answer(400, "{}")).isEqualTo(Outcome.refused("REJECTED"));
        assertThat(answer(500, "{}")).isEqualTo(Outcome.failed("UNAVAILABLE"));
    }

    @Test
    void theOneThatDoesNotAnswerInTimeIsATimeout() {
        telegram.beSlow(Duration.ofSeconds(2));

        assertThat(channel(telegram.url(), Calls.within(Duration.ofMillis(100))).send("42", "a", "b"))
                .isEqualTo(Outcome.failed("TIMEOUT"));
    }

    /** Telegram answers those: only an outage opens the circuit, not many people who blocked the bot. */
    @Test
    void refusalsDoNotOpenTheCircuit() {
        for (int i = 0; i < 25; i++) {
            answer(403, "{}");
        }
        assertThat(calls.circuitBreaker("telegram").getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        for (int i = 0; i < 25; i++) {
            answer(500, "{}");
        }
        assertThat(calls.circuitBreaker("telegram").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(channel.send("42", "a", "b")).isEqualTo(Outcome.failed("UNAVAILABLE"));
    }

    private Outcome answer(int status, String body) {
        telegram.answerNext(status, body);
        return channel.send("42", "a", "b");
    }

    private static TelegramChannel channel(String url, ExternalCallExecutor calls) {
        return new TelegramChannel(new TelegramApi(new TelegramProperties(FakeTelegram.TOKEN, "bot", url, Duration.ZERO,
                Duration.ZERO)), calls);
    }
}
