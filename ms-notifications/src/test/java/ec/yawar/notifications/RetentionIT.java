package ec.yawar.notifications;

import static ec.yawar.notifications.ContactRequestsIT.administrator;
import static ec.yawar.notifications.ContactRequestsIT.ask;
import static ec.yawar.notifications.ContactRequestsIT.key;
import static ec.yawar.notifications.ContactRequestsIT.list;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.notifications.application.delivery.Sender;
import ec.yawar.notifications.application.request.RetainedContacts;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** The restricted retention, switched on: a contact outlives the account only for a request of the blood bank. */
@DirtiesContext
@TestPropertySource(properties = {"yawar.notifications.lookback.retention-enabled=true",
    "yawar.notifications.lookback.retention-period=P30D",
    "yawar.notifications.lookback.key=another-key-of-the-tests-0123456789"})
class RetentionIT extends ApiIT {

    @Autowired Sender sender;
    @Autowired RetainedContacts retained;
    @Autowired TransactionTemplate tx;
    @Autowired ec.yawar.notifications.application.contact.ContactStore contacts;

    private final String chat = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L));

    @AfterEach
    void nothingIsLeftForTheNextTest() {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
    }

    @Test
    void aDonorWhoDonatedAndLeftCanStillBeAsked() throws Exception {
        Donor donor = gone(true);

        assertThat(json(200, list(donor.id()), administrator("one")).path("reachability").asString())
                .isEqualTo("REACHABLE");
        String request = json(201, ask(donor.id(), key()), administrator("one")).path("id").asString();
        sender.run();

        assertThat(json(200, list(donor.id()), administrator("one")).at("/items/0/status").asString())
                .isEqualTo("SENT");
        assertThat(TELEGRAM.sentTo(chat)).singleElement().satisfies(m -> assertThat(m.text())
                .startsWith("Comunícate con el banco de sangre\n\n"));
        assertThat(jdbc.sql("SELECT used_by FROM retained_contact_use WHERE request_id = ? AND donor_id = ?")
                .params(UUID.fromString(request), donor.id()).query(String.class).list()).containsExactly("one");
    }

    @Test
    void aTelegramThatFailsFallsToTheRetainedEmail() throws Exception {
        Donor donor = gone(true);
        TELEGRAM.answerTo(chat, 403, "{\"ok\":false,\"error_code\":403,\"description\":\"Forbidden: bot was blocked\"}");
        json(201, ask(donor.id(), key()), administrator("one"));

        sender.run();

        assertThat(jdbc.sql("SELECT channel || ' ' || status FROM delivery WHERE donor_id = ? ORDER BY channel")
                .param(donor.id()).query(String.class).list()).containsExactly("EMAIL SENT", "TELEGRAM FAILED");
        assertThat(rows("contact", donor)).as("nothing comes back to the directory").isZero();
    }

    /** Its own table and its own key; the rest of the service finds nobody. */
    @Test
    void onlyThisFlowReadsIt() throws Exception {
        Donor donor = gone(true);

        assertThat(rows("contact", donor)).isZero();
        byte[] sealed = jdbc.sql("SELECT email FROM retained_contact WHERE donor_id = ?").param(donor.id())
                .query(byte[].class).single();
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain(donor.email())
                .contains("lookback");
        waitForTheInbox(publish("appointments.appointment.booked", UUID.randomUUID().toString(), 0, """
                {"appointmentId":"%s","donorId":"%s","date":"2099-01-08"}""".formatted(UUID.randomUUID(), donor.id()))
                .eventId());
        waitForTheInbox(publish("donors.eligibility.changed", donor.id().toString(), 99, """
                {"donorId":"%s","userId":"%s","eligible":true,"nextEligibleDate":null,"profileComplete":true}"""
                .formatted(donor.id(), donor.user())).eventId());
        sender.run();
        assertThat(TELEGRAM.sentTo(chat)).isEmpty();
        assertThat(rows("delivery", donor)).isZero();
        assertThat(problem(409, "donor-not-ready", get(BASE + "/settings"), donor.token())).isNotNull();
    }

    @Test
    void aLateEventDoesNotStopTheRequest() throws Exception {
        Donor donor = gone(true);
        json(201, ask(donor.id(), key()), administrator("one"));
        donors.change(donor.id(), r -> r.withCommunications(true, 50));

        sender.run();

        assertThat(json(200, list(donor.id()), administrator("one")).at("/items/0/status").asString())
                .isEqualTo("SENT");
    }

    @Test
    void whoNeverDonatedLeavesNoTrace() throws Exception {
        Donor donor = gone(false);

        assertThat(rows("retained_contact", donor)).isZero();
        problem(409, "donor-not-reachable", ask(donor.id(), key()), administrator("one"));
    }

    @Test
    void itIsDeletedWhenThePeriodEnds() throws Exception {
        Instant start = Instant.parse("2027-01-01T12:00:00Z");
        CLOCK.stopAt(start);
        Donor donor = gone(true);
        CLOCK.stopAt(start.plus(Duration.ofDays(30)).minusSeconds(1));
        retained.purge();
        assertThat(rows("retained_contact", donor)).isEqualTo(1);

        CLOCK.stopAt(start.plus(Duration.ofDays(30)));
        problem(409, "donor-not-reachable", ask(donor.id(), key()), administrator("one"));
        retained.purge();
        assertThat(rows("retained_contact", donor)).isZero();
    }

    private Donor gone(boolean donated) {
        Donor donor = donor();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).withEmail(donor.email())
                .link(chat, Instant.now())));
        if (donated) {
            waitForTheInbox(publish("appointments.donation.recorded", UUID.randomUUID().toString(), 0, """
                    {"donationId":"%s","appointmentId":"%s","donorId":"%s","date":"2027-01-01"}"""
                    .formatted(UUID.randomUUID(), UUID.randomUUID(), donor.id())).eventId());
        }
        donors.change(donor.id(), Recipient::erase);
        return donor;
    }

    private long rows(String table, Donor donor) {
        assertThat(List.of("contact", "retained_contact", "delivery")).contains(table);
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE donor_id = ?").param(donor.id()).query(Long.class)
                .single();
    }
}
