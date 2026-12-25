package ec.yawar.notifications.infrastructure.telegram;

import ec.yawar.notifications.application.delivery.NotificationChannel;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.application.delivery.Stop;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.infrastructure.telegram.TelegramException.Kind;
import ec.yawar.platform.resilience.CallTimeoutException;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import org.springframework.stereotype.Component;

/** Sends through the bot. The fallback of an outage is the next try, and after the last one the email. */
@Component
class TelegramChannel implements NotificationChannel {

    /** What comes back when the button to stop the invitations is pressed starts with this. */
    static final String STOP = "stop:";
    private static final String STOP_BUTTON = "No quiero más invitaciones";

    private final TelegramApi telegram;
    private final ExternalCallExecutor calls;

    TelegramChannel(TelegramApi telegram, ExternalCallExecutor calls) {
        this.telegram = telegram;
        this.calls = calls;
    }

    @Override
    public Channel channel() {
        return Channel.TELEGRAM;
    }

    @Override
    public Outcome send(String address, String title, String text) {
        return send(address, title, text, null);
    }

    /** A chat has buttons: the way to stop the invitations is one under the message, and not a link in it. */
    @Override
    public Outcome send(String address, String title, String text, Stop stop) {
        return calls.call("telegram", () -> trySend(address, title + "\n\n" + text, stop),
                e -> Outcome.failed(e instanceof CallTimeoutException ? "TIMEOUT" : "UNAVAILABLE"));
    }

    /** A refusal is an answer: only an outage may count for the circuit breaker, so only that one is thrown. */
    private Outcome trySend(String chatId, String text, Stop stop) {
        try {
            if (stop == null) {
                telegram.send(chatId, text);
            } else {
                telegram.send(chatId, text, STOP_BUTTON, STOP + stop.code());
            }
            return Outcome.sent();
        } catch (TelegramException e) {
            if (e.kind() == Kind.UNAVAILABLE) {
                throw e;
            }
            return e.kind() == Kind.RATE_LIMITED ? Outcome.slowDown(e.retryAfter())
                    : Outcome.refused(e.kind() == Kind.BLOCKED ? Outcome.BLOCKED : "REJECTED");
        }
    }
}
