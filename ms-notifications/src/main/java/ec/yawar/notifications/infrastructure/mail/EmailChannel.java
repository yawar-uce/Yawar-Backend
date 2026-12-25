package ec.yawar.notifications.infrastructure.mail;

import ec.yawar.notifications.application.delivery.NotificationChannel;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.application.delivery.Stop;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.platform.resilience.CallTimeoutException;
import ec.yawar.platform.resilience.ExternalCallExecutor;
import jakarta.mail.SendFailedException;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** Sends a plain text over SMTP. The exceptions of the mail server hold the address, so none leaves this class. */
@Component
class EmailChannel implements NotificationChannel {

    private static final String STOP = "Si no quieres recibir más invitaciones a donar, puedes pedirlo aquí: ";

    private final JavaMailSender mail;
    private final ExternalCallExecutor calls;
    private final String from;

    EmailChannel(JavaMailSender mail, ExternalCallExecutor calls,
            @Value("${yawar.notifications.mail.from}") String from) {
        this.mail = mail;
        this.calls = calls;
        this.from = from;
    }

    @Override
    public Channel channel() {
        return Channel.EMAIL;
    }

    /** An email has no buttons: the link is the last line. Opening it stops nothing, the page it opens asks first. */
    @Override
    public Outcome send(String address, String title, String text, Stop stop) {
        return send(address, title, stop == null ? text : text + "\n\n" + STOP + stop.link());
    }

    @Override
    public Outcome send(String address, String title, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(address);
        message.setSubject(title);
        message.setText(text);
        return calls.call("smtp", () -> trySend(message),
                e -> Outcome.failed(e instanceof CallTimeoutException ? "TIMEOUT" : "UNAVAILABLE"));
    }

    private Outcome trySend(SimpleMailMessage message) {
        try {
            mail.send(message);
            return Outcome.sent();
        } catch (MailSendException e) {
            if (Arrays.stream(e.getMessageExceptions()).anyMatch(SendFailedException.class::isInstance)) {
                return Outcome.refused("REJECTED");
            }
            throw e;
        }
    }
}
