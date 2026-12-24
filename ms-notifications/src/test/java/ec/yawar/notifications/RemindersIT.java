package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.application.appointment.Reminders;
import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.delivery.Sender;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** The reminder of an appointment, with the clock stopped: booked on January 1st for the 8th at 14:30 UTC. */
class RemindersIT extends ApiIT {

    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";
    private static final Instant BOOKING = Instant.parse("2027-01-01T12:00:00Z");
    private static final Instant TIME = Instant.parse("2027-01-07T14:30:00Z");

    @Autowired Reminders reminders;
    @Autowired Sender sender;
    @Autowired ContactStore contacts;
    @Autowired TransactionTemplate tx;

    private final UUID appointment = UUID.randomUUID();
    private Donor donor;

    @BeforeEach
    void booking() {
        CLOCK.stopAt(BOOKING);
        donor = donor();
    }

    @AfterEach
    void nothingIsLeftForTheNextTest() {
        jdbc.sql("DELETE FROM appointment").update();
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
    }

    @Test
    void aDayBeforeAndOnlyOnce() {
        booked(0, "2027-01-08T14:30:00Z");
        CLOCK.stopAt(TIME.minusSeconds(1));
        reminders.run();
        assertThat(kinds()).containsExactly("APPOINTMENT_BOOKED");

        CLOCK.stopAt(TIME);
        reminders.run();
        reminders.run();

        assertThat(kinds()).containsExactly("APPOINTMENT_BOOKED", "APPOINTMENT_REMINDER");
        assertThat(jdbc.sql("SELECT body FROM notification WHERE kind = 'APPOINTMENT_REMINDER' "
                        + "AND audiences @> ARRAY[?]::text[]").param("donor:" + donor.id()).query(String.class).single())
                .contains("viernes 8 de enero de 2027 a las 09:30 en Centro Norte, Av. Prensa 1");
    }

    @Test
    void afterAnOutageItStillGoesOutButNeverOnceItBegan() {
        booked(0, "2027-01-08T14:30:00Z");
        CLOCK.stopAt(Instant.parse("2027-01-08T14:29:59Z"));
        reminders.run();
        assertThat(kinds()).containsExactly("APPOINTMENT_BOOKED", "APPOINTMENT_REMINDER");

        UUID late = UUID.randomUUID();
        event(BOOKED, 0, late, "2027-01-09T14:30:00Z", "");
        CLOCK.stopAt(Instant.parse("2027-01-09T14:30:00Z"));
        reminders.run();
        assertThat(kinds()).containsOnlyOnce("APPOINTMENT_REMINDER");
    }

    @Test
    void cancellingOrDonatingRemovesIt() {
        booked(0, "2027-01-08T14:30:00Z");
        event(CANCELLED, 1, appointment, "2027-01-08T14:30:00Z", ",\"reason\":\"DONOR\"");
        UUID other = UUID.randomUUID();
        event(BOOKED, 0, other, "2027-01-08T14:30:00Z", "");
        event("appointments.donation.recorded", 1, other, "2027-01-08T14:30:00Z", "");

        CLOCK.stopAt(TIME);
        reminders.run();

        assertThat(kinds()).doesNotContain("APPOINTMENT_REMINDER");
    }

    /** The pair of a change has no order, and the cancellation of the old place never touches the new one. */
    @Test
    void aChangeMovesItWhateverArrivesFirst() {
        event(CANCELLED, 1, appointment, "2027-01-08T14:30:00Z", ",\"reason\":\"RESCHEDULED\"");
        booked(1, "2027-01-10T14:30:00Z");
        booked(0, "2027-01-08T14:30:00Z");
        assertThat(kinds()).as("the old place is not confirmed after the new one")
                .containsExactly("APPOINTMENT_RESCHEDULED");

        CLOCK.stopAt(TIME);
        reminders.run();
        assertThat(kinds()).doesNotContain("APPOINTMENT_REMINDER");

        CLOCK.stopAt(Instant.parse("2027-01-09T14:30:00Z"));
        reminders.run();
        assertThat(kinds()).containsExactly("APPOINTMENT_RESCHEDULED", "APPOINTMENT_REMINDER");
    }

    @Test
    void whoBooksTheSameDayGetsOnlyTheConfirmation() {
        CLOCK.stopAt(TIME.plusSeconds(60));
        booked(0, "2027-01-08T14:30:00Z");
        reminders.run();

        assertThat(kinds()).containsExactly("APPOINTMENT_BOOKED");
    }

    @Test
    void twoReplicasRemindOnce() throws Exception {
        booked(0, "2027-01-08T14:30:00Z");
        CLOCK.stopAt(TIME);
        try (var replicas = Executors.newFixedThreadPool(4)) {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                runs.add(replicas.submit(reminders::run));
            }
            for (Future<?> run : runs) {
                run.get();
            }
        }

        assertThat(kinds()).containsOnlyOnce("APPOINTMENT_REMINDER");
    }

    @Test
    void theDeletedAccountIsNotRemindedAndItsAppointmentsAreGone() {
        booked(0, "2027-01-08T14:30:00Z");
        donors.change(donor.id(), r -> r.erase());
        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isZero();
        booked(1, "2027-01-08T14:30:00Z");
        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isZero();
    }

    /** The mail server was down all day: nobody is told to go to an appointment that already began or was cancelled. */
    @Test
    void whatCouldNotBeSentInTimeIsNotSentLate() {
        withEmail();
        booked(0, "2027-01-08T14:30:00Z");
        CLOCK.stopAt(TIME);
        reminders.run();
        CLOCK.stopAt(Instant.parse("2027-01-08T14:30:00Z"));
        sender.run();

        assertThat(jdbc.sql("SELECT DISTINCT status || ' ' || error_code FROM delivery WHERE donor_id = ?")
                .param(donor.id()).query(String.class).list()).containsExactly("FAILED EXPIRED");
    }

    @Test
    void cancellingAlsoStopsAReminderThatIsWaitingToGoOut() {
        booked(0, "2027-01-08T14:30:00Z");
        withEmail();
        CLOCK.stopAt(TIME);
        reminders.run();
        event(CANCELLED, 1, appointment, "2027-01-08T14:30:00Z", ",\"reason\":\"DONOR\"");

        assertThat(jdbc.sql("SELECT status FROM delivery WHERE donor_id = ?").param(donor.id()).query(String.class)
                .list()).containsExactly("CANCELLED");
    }

    @Test
    void anAppointmentThatPassedIsForgotten() {
        booked(0, "2027-01-08T14:30:00Z");
        CLOCK.stopAt(Instant.parse("2027-01-08T14:30:00Z").plus(Duration.ofDays(8)));
        reminders.run();

        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isZero();
    }

    private void withEmail() {
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).withEmail(donor.email())));
    }

    private void booked(long version, String startsAt) {
        event(BOOKED, version, appointment, startsAt, "");
    }

    private void event(String type, long version, UUID id, String startsAt, String more) {
        var event = envelope(type, id.toString(), version, """
                {"appointmentId":"%s","donorId":"%s","slotId":"%s","pointId":"%s","date":"%s","startsAt":"%s",
                 "pointName":"Centro Norte","pointAddress":"Av. Prensa 1"%s}""".formatted(id, donor.id(),
                UUID.randomUUID(), UUID.randomUUID(), startsAt.substring(0, 10), startsAt, more));
        var atTheClock = new ec.yawar.platform.envelope.Envelope(event.eventId(), event.eventType(), event.aggregateId(),
                event.aggregateVersion(), CLOCK.instant(), 1, event.correlationId(), null, null, event.producer(),
                event.payload());
        send(atTheClock);
        waitForTheInbox(event.eventId());
    }

    private List<String> kinds() {
        return jdbc.sql("SELECT kind FROM notification WHERE audiences @> ARRAY[?]::text[] ORDER BY created_at, kind DESC")
                .param("donor:" + donor.id()).query(String.class).list();
    }
}
