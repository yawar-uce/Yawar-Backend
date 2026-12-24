package ec.yawar.notifications.infrastructure.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import ec.yawar.notifications.Calls;
import ec.yawar.notifications.application.delivery.Outcome;
import ec.yawar.notifications.domain.contact.Channel;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

class EmailChannelTest {

    private final JavaMailSender server = mock(JavaMailSender.class);
    private final EmailChannel channel = new EmailChannel(server, Calls.within(Duration.ofMillis(500)),
            "Yawar <no-reply@yawar.test>");

    @Test
    void itIsAPlainTextWithTheTitleAsSubject() {
        assertThat(channel.channel()).isEqualTo(Channel.EMAIL);
        assertThat(channel.send("ana@example.com", "Tu cita", "Te esperamos.")).isEqualTo(Outcome.sent());

        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(server).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly("ana@example.com");
        assertThat(sent.getValue().getFrom()).isEqualTo("Yawar <no-reply@yawar.test>");
        assertThat(sent.getValue().getSubject()).isEqualTo("Tu cita");
        assertThat(sent.getValue().getText()).isEqualTo("Te esperamos.");
    }

    @Test
    void anAddressTheServerRefusesIsNotTriedAgain() {
        doThrow(new MailSendException(Map.of("m", new SendFailedException("550 ana@example.com"))))
                .when(server).send(any(SimpleMailMessage.class));

        assertThat(channel.send("ana@example.com", "a", "b")).isEqualTo(Outcome.refused("REJECTED"));
    }

    @Test
    void anOutageIsTriedAgain() {
        doThrow(new MailSendException("down", new MessagingException("ana@example.com")),
                new MailAuthenticationException("password")).when(server).send(any(SimpleMailMessage.class));

        assertThat(channel.send("ana@example.com", "a", "b")).isEqualTo(Outcome.failed("UNAVAILABLE"));
        assertThat(channel.send("ana@example.com", "a", "b")).isEqualTo(Outcome.failed("UNAVAILABLE"));
    }

    @Test
    void aServerThatDoesNotAnswerIsATimeout() {
        org.mockito.Mockito.doAnswer(call -> {
            Thread.sleep(3000);
            return null;
        }).when(server).send(any(SimpleMailMessage.class));

        assertThat(channel.send("ana@example.com", "a", "b")).isEqualTo(Outcome.failed("TIMEOUT"));
    }
}
