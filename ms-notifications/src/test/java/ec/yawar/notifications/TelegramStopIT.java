package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Texts;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** Stopping the invitations of campaigns from the chat of Telegram, with the button under each invitation. */
class TelegramStopIT extends InvitationTests {

    private static final String SETTINGS = BASE + "/settings";
    private static final String BUTTON = "No quiero más invitaciones";

    @Autowired Messages messages;

    @Test
    void theInvitationInTelegramHasTheButton() throws Exception {
        Donor donor = withTelegram(true);
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.donationThanks(LocalDate.of(2027, 1, 8)));
        sender.run();
        assertThat(TELEGRAM.buttonsTo(chat)).as("no other message has it").isEmpty();

        invite(donor);
        sender.run();

        assertThat(TELEGRAM.buttonsTo(chat)).singleElement().satisfies(button -> {
            assertThat(button.text()).isEqualTo(BUTTON);
            assertThat(button.data()).matches("stop:[A-Za-z0-9_-]{43}");
            assertThat(button.data().getBytes()).as("Telegram takes 64 bytes").hasSizeLessThanOrEqualTo(64);
        });
        assertThat(TELEGRAM.sentTo(chat)).hasSize(2).last()
                .satisfies(m -> assertThat(m.text()).endsWith(BOOK).doesNotContain("unsubscribe"));
        assertThat(jdbc.sql("SELECT string_agg(c::text, ' ') FROM campaign_stop_code c WHERE donor_id = ?")
                .param(donor.id()).query(String.class).single()).isNotBlank()
                .doesNotContain(TELEGRAM.buttonsTo(chat).getFirst().data().substring(5));
    }

    @Test
    void pressingTheButtonStopsTheInvitationsAndNothingElse() throws Exception {
        Donor donor = withTelegram(true);
        String button = invitedButton(donor);

        String press = TELEGRAM.press(chat, button);

        assertThat(botSaid(2)).hasSize(2).last().satisfies(m -> assertThat(m.text()).startsWith("Listo."));
        assertThat(TELEGRAM.answeredPresses()).as("the button stops waiting").contains(press);
        JsonNode settings = json(200, get(SETTINGS), donor.token());
        assertThat(settings.path("campaignInvitations").asBoolean(true)).isFalse();
        assertThat(settings.at("/consents/communications").asBoolean()).isTrue();
        assertThat(settings.path("channel").asString()).isEqualTo("TELEGRAM");
        assertThat(outcomes(invite(donor))).containsExactly("SKIPPED_OPT_OUT");
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.canDonateAgain());
        sender.run();
        assertThat(botSaid(3)).hasSize(3).last().satisfies(m -> assertThat(m.text()).startsWith("Ya puedes volver"));
    }

    /** Pressed again, too old or made up: the bot says the same, and nothing changes. */
    @Test
    void aButtonThatDoesNotWorkChangesNothing() throws Exception {
        Donor donor = withTelegram(true);
        String button = invitedButton(donor);
        TELEGRAM.press(chat, button);
        assertThat(botSaid(2)).hasSize(2);
        turnOn(donor);

        TELEGRAM.press(chat, button);
        TELEGRAM.press(chat, "stop:" + "x".repeat(43));
        TELEGRAM.press(chat, "something-else");
        List<FakeTelegram.Sent> said = botSaid(5);

        assertThat(said).hasSize(5);
        assertThat(said.subList(2, 5)).extracting(FakeTelegram.Sent::text).containsOnly(said.get(2).text())
                .allSatisfy(text -> assertThat(text).startsWith("Ese botón ya no sirve."));
        assertThat(json(200, get(SETTINGS), donor.token()).path("campaignInvitations").asBoolean()).isTrue();
    }

    @Test
    void theButtonWorksForNinetyDays() throws Exception {
        Donor donor = withTelegram(true);
        String button = invitedButton(donor);
        CLOCK.advance(Duration.ofDays(90));

        TELEGRAM.press(chat, button);

        assertThat(botSaid(2)).hasSize(2).last().satisfies(m -> assertThat(m.text()).startsWith("Ese botón ya no sirve."));
        assertThat(json(200, get(SETTINGS), donor.token()).path("campaignInvitations").asBoolean()).isTrue();
    }

    /** The button of the only invitation in the chat. */
    private String invitedButton(Donor donor) {
        invite(donor);
        sender.run();
        assertThat(TELEGRAM.buttonsTo(chat)).as("the invitation has the button").hasSize(1);
        return TELEGRAM.buttonsTo(chat).getFirst().data();
    }

    /** What the bot wrote in the chat, once there are that many messages; whatever there is when the patience ends. */
    private List<FakeTelegram.Sent> botSaid(int messages) throws InterruptedException {
        long end = System.nanoTime() + PATIENCE.toNanos();
        while (TELEGRAM.sentTo(chat).size() < messages && System.nanoTime() < end) {
            Thread.sleep(50);
        }
        return TELEGRAM.sentTo(chat);
    }

    private void turnOn(Donor donor) throws Exception {
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");
        assertThat(call(body(put(SETTINGS).header("If-Match", etag),
                "{\"channel\":\"TELEGRAM\",\"campaignInvitations\":true}"), donor.token()).getStatus()).isEqualTo(200);
    }
}
