package ec.yawar.notifications.infrastructure.mail;

import ec.yawar.notifications.application.delivery.NotificationChannel;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** Red: it does not send yet. */
@Component
class EmailChannel implements NotificationChannel {

    EmailChannel(JavaMailSender mail, ExternalCallExecutor calls, @Value("${yawar.notifications.mail.from:}") String from) {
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
