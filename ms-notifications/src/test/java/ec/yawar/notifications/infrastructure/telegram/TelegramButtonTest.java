package ec.yawar.notifications.infrastructure.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.Calls;
import ec.yawar.notifications.FakeTelegram;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.application.delivery.Stop;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The button under an invitation and what comes back when somebody presses it, against a Telegram of the tests. */
class TelegramButtonTest {

    private final FakeTelegram telegram = new FakeTelegram();
    private final TelegramApi api = new TelegramApi(new TelegramProperties(FakeTelegram.TOKEN, "bot", telegram.url(),
            Duration.ZERO, Duration.ofMillis(1)));
    private final TelegramChannel channel = new TelegramChannel(api, Calls.within(Duration.ofSeconds(5)));

    @Test
    void anInvitationGoesWithTheButtonAndWithoutTheLink() {
        Outcome outcome = channel.send("42", "Tu donación puede ayudar", "Reserva tu cita.",
                new Stop("ONE-TIME", "http://localhost:5173/unsubscribe#ONE-TIME"));

        assertThat(outcome).isEqualTo(Outcome.sent());
        assertThat(telegram.sentTo("42")).extracting(FakeTelegram.Sent::text)
                .containsExactly("Tu donación puede ayudar\n\nReserva tu cita.");
        assertThat(telegram.buttonsTo("42"))
                .containsExactly(new FakeTelegram.Button("42", "No quiero más invitaciones", "stop:ONE-TIME"));
    }

    @Test
    void aMessageWithNothingToStopHasNoButton() {
        channel.send("42", "Tu cita", "Te esperamos.", null);
        channel.send("42", "Tu cita", "Te esperamos.");

        assertThat(telegram.sentTo("42")).hasSize(2);
        assertThat(telegram.buttonsTo("42")).isEmpty();
    }

    /** Telegram only gives what it is asked for: without the name of the presses, no press would ever arrive. */
    @Test
    void thePressesAreAskedForAndRead() {
        telegram.write("42", "/start abc");
        String press = telegram.press("42", "stop:ONE-TIME");
        telegram.press("-7", "group", "stop:OTHER");

        List<TelegramApi.Update> updates = api.updates(0);

        assertThat(telegram.allowedUpdates()).containsExactlyInAnyOrder("message", "callback_query");
        assertThat(updates).extracting(TelegramApi.Update::chatId).containsExactly("42", "42", "-7");
        assertThat(updates).extracting(TelegramApi.Update::text).containsExactly("/start abc", "", "");
        assertThat(updates.get(0).press()).isNull();
        assertThat(updates.get(1).press()).isEqualTo(new TelegramApi.Press(press, "stop:ONE-TIME"));
        assertThat(updates.get(2).press()).as("a group is not read").isNull();
    }

    @Test
    void aPressIsAnswered() {
        String press = telegram.press("42", "stop:ONE-TIME");

        api.answer(press);

        assertThat(telegram.answeredPresses()).containsExactly(press);
    }
}
