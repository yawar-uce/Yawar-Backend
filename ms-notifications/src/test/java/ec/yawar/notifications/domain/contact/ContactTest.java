package ec.yawar.notifications.domain.contact;

import static ec.yawar.notifications.domain.contact.Channel.EMAIL;
import static ec.yawar.notifications.domain.contact.Channel.PUSH;
import static ec.yawar.notifications.domain.contact.Channel.TELEGRAM;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ContactTest {

    private static final Instant NOW = Instant.parse("2026-12-23T15:04:00Z");
    private final Contact nobody = Contact.none(UUID.randomUUID());
    private final Contact mail = nobody.withEmail("persona@example.com");

    @Test
    void withoutAddressNorChatThereIsOnlyTheInbox() {
        assertThat(nobody.channel()).isEqualTo(EMAIL);
        assertThat(nobody.effectiveChannel()).isNull();
        assertThat(nobody.choose(PUSH).effectiveChannel()).isNull();
    }

    @Test
    void emailAndPushGoOutByEmail() {
        assertThat(mail.email()).isEqualTo("persona@example.com");
        assertThat(mail.effectiveChannel()).isEqualTo(EMAIL);
        assertThat(mail.choose(PUSH).channel()).isEqualTo(PUSH);
        assertThat(mail.choose(PUSH).effectiveChannel()).isEqualTo(EMAIL);
    }

    @Test
    void linkingAChatChoosesTelegram() {
        Contact linked = mail.link("42", NOW);

        assertThat(linked).isEqualTo(new Contact(mail.donorId(), TELEGRAM, "persona@example.com", "42", NOW, 0));
        assertThat(linked.effectiveChannel()).isEqualTo(TELEGRAM);
        assertThat(linked.choose(EMAIL).effectiveChannel()).isEqualTo(EMAIL);
    }

    @Test
    void withAChatAndNoAddressTheChatIsUsedWhateverWasChosen() {
        assertThat(nobody.link("42", NOW).choose(EMAIL).effectiveChannel()).isEqualTo(TELEGRAM);
    }

    @Test
    void unlinkingForgetsTheChatAndGoesBackToEmail() {
        assertThat(mail.link("42", NOW).unlink()).isEqualTo(mail);
        assertThat(mail.link("42", NOW).choose(PUSH).unlink()).isEqualTo(mail.choose(PUSH));
        assertThat(mail.unlink()).isEqualTo(mail);
    }

    @Test
    void itsTextHasNeitherTheAddressNorTheChat() {
        assertThat(mail.link("4242", NOW).toString()).doesNotContain("persona", "4242");
    }
}
