package ec.yawar.notifications.infrastructure.telegram;

import ec.yawar.notifications.application.delivery.NotificationChannel;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import org.springframework.stereotype.Component;

/** Red: it does not send yet. */
@Component
class TelegramChannel implements NotificationChannel {

    TelegramChannel(TelegramApi telegram, ExternalCallExecutor calls) {
    }

    @Override
    public Channel channel() {
        return Channel.PUSH;
    }

    @Override
    public Outcome send(String address, String title, String text) {
        return Outcome.failed("NOT_YET");
    }
}
