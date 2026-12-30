package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.application.delivery.Deliveries.Ready;
import ec.yawar.notifications.application.delivery.Outcome.Result;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Message;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Sends what is due, channel by channel. Several replicas can run it at once. */
@Service
public class Sender {

    private static final String NO_ADDRESS = "NO_ADDRESS";
    private static final Duration DEFAULT_PAUSE = Duration.ofSeconds(30);

    private final Deliveries deliveries;
    private final List<NotificationChannel> channels;
    private final SendRate rate;
    private final String webUrl;

    Sender(Deliveries deliveries, List<NotificationChannel> channels, SendRate rate,
            @Value("${yawar.notifications.web-url}") String webUrl) {
        this.deliveries = deliveries;
        // Telegram first: what it gives up goes out by email in the same run.
        this.channels = channels.stream().sorted((a, b) -> b.channel().compareTo(a.channel())).toList();
        this.rate = rate;
        this.webUrl = webUrl;
    }

    public void run() {
        channels.forEach(this::run);
    }

    private void run(NotificationChannel channel) {
        Optional<Ready> next;
        while (!Thread.currentThread().isInterrupted() && (next = deliveries.next(channel.channel())).isPresent()) {
            Ready ready = next.get();
            if (ready.address() == null) {
                deliveries.record(ready, Outcome.refused(NO_ADDRESS));
                continue;
            }
            if (!rate.take(channel.channel())) {
                deliveries.giveBack(ready.delivery());
                return;
            }
            Message message = ready.delivery().message();
            Outcome outcome = channel.send(ready.address(), message.title(), text(message), stop(ready));
            deliveries.record(ready, outcome);
            if (outcome.result() == Result.SLOW_DOWN) {
                pause(channel.channel(), outcome);
                return;
            }
        }
    }

    private void pause(Channel channel, Outcome outcome) {
        rate.pause(channel, outcome.retryAfter() == null ? DEFAULT_PAUSE : outcome.retryAfter());
    }

    /** The page of the web app reads the code after the #, which no server ever receives. */
    private Stop stop(Ready ready) {
        String code = ready.stopCode();
        return code == null ? null : new Stop(code, webUrl + "/unsubscribe#" + code);
    }

    private String text(Message message) {
        return message.link() == null ? message.body() : message.body() + "\n\n" + webUrl + message.link();
    }
}
