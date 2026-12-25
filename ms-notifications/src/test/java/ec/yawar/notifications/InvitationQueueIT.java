package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.application.invitation.InvitationStore.Origin;
import ec.yawar.notifications.application.invitation.Invitations;
import ec.yawar.notifications.application.invitation.Invitations.Invitation;
import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.notifications.domain.message.Visit;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The invitations of campaigns share the limit of Telegram with the messages of the appointments, and thousands of them
 * are queued at once: they go after everything else, and none is lost. The clock of the service stands still and moves
 * only when the test says, so nothing here depends on how fast the machine is.
 */
class InvitationQueueIT extends InvitationTests {

    private static final int INVITATIONS = 5_000;
    private static final int DONORS = 100;
    /** What Telegram takes before it answers 429, and for how long it asks to wait. */
    private static final int BURST = 400;
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final String REMINDER = "Recuerda tu cita para donar";
    private static final Visit VISIT = new Visit(LocalDate.of(2027, 1, 8), Instant.parse("2027-01-08T14:30:00Z"),
            "Centro Norte", "Av. Prensa 1");

    @Autowired Invitations invitations;
    @Autowired Messages messages;

    @BeforeEach
    void nothingElseWaits() {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
        redis.delete("notifications:pause:TELEGRAM");
        CLOCK.stopAt(Instant.parse("2027-01-07T14:00:00Z"));
    }

    @AfterEach
    void telegramTakesEverythingAgain() {
        TELEGRAM.noLimit();
    }

    @Test
    void aMessageOfAnAppointmentGoesBeforeAnInvitationThatWaitedLonger() {
        Donor donor = withTelegram(false);
        invite(donor);
        CLOCK.advance(Duration.ofMinutes(10));
        messages.toDonor("reminder:" + UUID.randomUUID(), donor.id(), Texts.reminder(VISIT));

        sender.run();

        assertThat(TELEGRAM.sentTo(chat)).extracting(sent -> sent.text().lines().findFirst().orElseThrow())
                .containsExactly(REMINDER, SUBJECT);
    }

    @Test
    void aReminderDoesNotWaitBehindFiveThousandInvitationsAndNoneIsLost() {
        String run = "queue-" + UUID.randomUUID();
        List<Donor> donors = new ArrayList<>();
        List<String> chats = new ArrayList<>();
        long firstChat = ThreadLocalRandom.current().nextLong(10_000_000_000L, 90_000_000_000L);
        for (int i = 0; i < DONORS; i++) {
            Donor donor = consenting();
            String chatOfThisOne = Long.toString(firstChat + i);
            tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).link(chatOfThisOne, CLOCK.instant())));
            donors.add(donor);
            chats.add(chatOfThisOne);
        }
        for (int from = 0; from < INVITATIONS; from += 500) {
            int first = from;
            tx.executeWithoutResult(t -> {
                for (int i = first; i < first + 500; i++) {
                    invitations.receive(new Invitation(UUID.randomUUID(), donors.get(i % DONORS).id(), SUBJECT, BODY),
                            new Origin(UUID.randomUUID(), run));
                }
            });
        }
        assertThat(pending()).isEqualTo(INVITATIONS);
        Set<String> mine = new HashSet<>(chats);

        // Telegram takes some and then says 429: the channel stops, and the invitation it refused is not spent.
        TELEGRAM.limitSends(BURST, WAIT);
        sender.run();
        assertThat(sentTo(mine)).hasSize(BURST);
        assertThat(pending()).isEqualTo(INVITATIONS - BURST);

        // Somebody has an appointment tomorrow. The reminder is written with 4,600 invitations before it in the queue.
        CLOCK.advance(Duration.ofSeconds(10));
        String reminder = "reminder:" + UUID.randomUUID();
        messages.toDonor(reminder, donors.get(7).id(), Texts.reminder(VISIT));
        sender.run();
        assertThat(sentTo(mine)).as("Telegram asked to wait: nothing goes out").hasSize(BURST);

        // The wait Telegram asked for is over: the reminder is the first one out.
        theWaitEnds(WAIT.minusSeconds(10));
        Instant open = CLOCK.instant();
        sender.run();
        FakeTelegram.Sent first = sentTo(mine).get(BURST);
        assertThat(first.chat()).isEqualTo(chats.get(7));
        assertThat(first.text()).startsWith(REMINDER);
        assertThat(jdbc.sql("SELECT sent_at FROM delivery WHERE source = ?").param(reminder)
                .query(OffsetDateTime.class).single().toInstant()).as("as soon as Telegram takes messages again")
                .isEqualTo(open);

        // Every invitation goes out in the end, once, and ms-campaigns is told once about each.
        int rounds = 0;
        while (pending() > 0 && rounds++ < 2 * INVITATIONS / BURST) {
            theWaitEnds(WAIT);
            sender.run();
        }
        assertThat(pending()).isZero();
        List<FakeTelegram.Sent> all = sentTo(mine);
        assertThat(all).hasSize(INVITATIONS + 1);
        assertThat(all.stream().filter(sent -> sent.text().startsWith(SUBJECT)).count()).isEqualTo(INVITATIONS);
        assertThat(jdbc.sql("""
                SELECT d.status, d.attempts, count(*) AS deliveries FROM delivery d
                  JOIN invitation i ON d.source = 'invitation:' || i.invitation_id
                 WHERE i.correlation_id = ? GROUP BY d.status, d.attempts""").param(run).query().listOfRows())
                .as("a 429 is not a try").singleElement().satisfies(row -> assertThat(row)
                        .containsEntry("status", "SENT").containsEntry("attempts", 1)
                        .containsEntry("deliveries", (long) INVITATIONS));
        Map<String, Object> told = jdbc.sql("""
                SELECT count(*) AS answers, count(DISTINCT o.aggregate_id) AS invitations,
                       count(*) FILTER (WHERE o.payload ->> 'outcome' = 'SENT') AS sent
                  FROM outbox o JOIN invitation i ON o.aggregate_id = i.invitation_id::text
                 WHERE i.correlation_id = ? AND o.event_type = ?""").param(run).param(OUTCOME).query().singleRow();
        assertThat(told).containsEntry("answers", (long) INVITATIONS).containsEntry("invitations", (long) INVITATIONS)
                .containsEntry("sent", (long) INVITATIONS);
    }

    /** Time passes for the service, for Redis, which keeps the pause with its own clock, and for Telegram. */
    private void theWaitEnds(Duration wait) {
        CLOCK.advance(wait);
        redis.delete("notifications:pause:TELEGRAM");
        TELEGRAM.refill();
    }

    private long pending() {
        return jdbc.sql("SELECT count(*) FROM delivery WHERE status = 'PENDING'").query(Long.class).single();
    }

    private static List<FakeTelegram.Sent> sentTo(Set<String> chats) {
        return TELEGRAM.sent().stream().filter(sent -> chats.contains(sent.chat())).toList();
    }
}
