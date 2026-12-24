package ec.yawar.notifications.infrastructure.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ec.yawar.notifications.FakeTelegram;
import ec.yawar.notifications.infrastructure.telegram.TelegramException.Kind;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The client of the Bot API against a Telegram of the tests. */
class TelegramApiTest {

    private final FakeTelegram telegram = new FakeTelegram();
    private final TelegramApi api = api(FakeTelegram.TOKEN, telegram.url());

    @Test
    void whatIsWrittenInAPrivateChatIsReadOnce() {
        telegram.write("42", "/start abc");
        telegram.write("-7", "group", "/start abc");

        List<TelegramApi.Update> updates = api.updates(0);

        assertThat(updates).extracting(TelegramApi.Update::chatId).containsExactly("42", "-7");
        assertThat(updates).extracting(TelegramApi.Update::text).as("a group is not read").containsExactly("/start abc", "");
        assertThat(api.updates(updates.getLast().id() + 1)).isEmpty();
    }

    @Test
    void aMessageIsSent() {
        api.send("42", "Tu cita: mañana a las 09:30");

        assertThat(telegram.sentTo("42")).containsExactly(new FakeTelegram.Sent("42", "Tu cita: mañana a las 09:30"));
    }

    @ParameterizedTest
    @CsvSource({"429,RATE_LIMITED,30", "403,BLOCKED,", "400,REJECTED,", "500,UNAVAILABLE,", "401,UNAVAILABLE,"})
    void eachRefusalHasItsKind(int status, Kind kind, Long wait) {
        telegram.answerNext(status, "{\"ok\":false,\"parameters\":{\"retry_after\":30}}");

        TelegramException e = catchThrowableOfType(TelegramException.class, () -> api.send("42", "x"));

        assertThat(e.kind()).isEqualTo(kind);
        assertThat(e.retryAfter()).isEqualTo(wait == null ? null : Duration.ofSeconds(wait));
    }

    @Test
    void anAnswerThatIsNotJsonIsAnOutage() {
        telegram.answerNext(200, "<html>");
        telegram.answerNext(429, "<html>");

        assertThat(catchThrowableOfType(TelegramException.class, () -> api.send("42", "x")).kind())
                .isEqualTo(Kind.UNAVAILABLE);
        assertThat(catchThrowableOfType(TelegramException.class, () -> api.send("42", "x")).retryAfter()).isNull();
    }

    /** The HTTP client writes the address, and with it the token, in the text of its exceptions. */
    @Test
    void theErrorNeverHoldsTheTokenNorTheMessage() {
        TelegramException e = catchThrowableOfType(TelegramException.class,
                () -> api(FakeTelegram.TOKEN, "http://127.0.0.1:1").send("4242", "secreto"));

        StringWriter all = new StringWriter();
        e.printStackTrace(new PrintWriter(all));
        assertThat(e.kind()).isEqualTo(Kind.UNAVAILABLE);
        assertThat(all.toString()).doesNotContain("TEST-TOKEN", "4242", "secreto");
        assertThat(properties(FakeTelegram.TOKEN, "x").toString()).doesNotContain("TEST-TOKEN");
    }

    @Test
    void withoutATokenThereIsNoBot() {
        assertThat(api.available()).isTrue();
        assertThat(api("", telegram.url()).available()).isFalse();
        assertThat(api.linkFor("abc")).isEqualTo("https://t.me/yawar_test_bot?start=abc");
    }

    private static TelegramApi api(String token, String url) {
        return new TelegramApi(properties(token, url));
    }

    private static TelegramProperties properties(String token, String url) {
        return new TelegramProperties(token, "yawar_test_bot", url, Duration.ZERO, Duration.ofMillis(1));
    }
}
