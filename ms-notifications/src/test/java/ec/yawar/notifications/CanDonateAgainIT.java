package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** "You can donate again": only when the wait ends, and only for who agreed to be written to. */
class CanDonateAgainIT extends ApiIT {

    private final UUID donor = UUID.randomUUID();

    @Test
    void whenTheWaitEndsTheDonorIsToldOnce() {
        consent(true, 1);
        eligible(false, 2);
        eligible(true, 3);
        eligible(true, 4);
        assertThat(messages()).isEqualTo(1);

        eligible(false, 5);
        eligible(true, 6);
        assertThat(messages()).as("after another donation").isEqualTo(2);
    }

    @Test
    void theFirstSnapshotTellsNothing() {
        consent(true, 1);
        eligible(true, 2);

        assertThat(messages()).isZero();
    }

    @Test
    void whoDidNotAgreeIsNotTold() {
        eligible(false, 2);
        eligible(true, 3);
        consent(true, 4);
        consent(false, 5);
        eligible(false, 6);
        eligible(true, 7);

        assertThat(messages()).isZero();
    }

    @Test
    void aLateEventTellsNothing() {
        consent(true, 1);
        eligible(true, 5);
        eligible(false, 3);
        eligible(true, 4);

        assertThat(messages()).isZero();
    }

    /** ADR-047: the donor sees everything that is stored, also the appointments kept for the reminder. */
    @Test
    void theSettingsShowTheAppointmentsToCome() throws Exception {
        CLOCK.stopAt(Instant.parse("2027-01-01T12:00:00Z"));
        Donor owner = donor();
        UUID second = appointment(owner, "2027-01-20T14:30:00Z");
        UUID first = appointment(owner, "2027-01-08T14:30:00Z");
        appointment(donor(), "2027-01-08T14:30:00Z");

        JsonNode all = json(200, get(BASE + "/settings"), owner.token()).path("appointments");
        assertThat(all.valueStream().map(a -> a.path("appointmentId").asString()))
                .containsExactly(first.toString(), second.toString());
        JsonNode one = all.get(0);
        assertThat(one.path("date").asString()).isEqualTo("2027-01-08");
        assertThat(one.path("startsAt").asString()).isEqualTo("2027-01-08T14:30:00Z");
        assertThat(one.path("reminderAt").asString()).isEqualTo("2027-01-07T14:30:00Z");
        assertThat(one.path("pointName").asString()).isEqualTo("Centro Norte");
        assertThat(one.path("pointAddress").asString()).isEqualTo("Av. Prensa 1");

        CLOCK.stopAt(Instant.parse("2027-01-08T14:30:00Z"));
        assertThat(json(200, get(BASE + "/settings"), owner.token()).path("appointments")).hasSize(1);
    }

    private UUID appointment(Donor owner, String startsAt) {
        UUID id = UUID.randomUUID();
        waitForTheInbox(publish("appointments.appointment.booked", id.toString(), 0, """
                {"appointmentId":"%s","donorId":"%s","date":"%s","startsAt":"%s","pointName":"Centro Norte",
                 "pointAddress":"Av. Prensa 1"}""".formatted(id, owner.id(), startsAt.substring(0, 10), startsAt))
                .eventId());
        return id;
    }

    private void eligible(boolean eligible, long version) {
        waitForTheInbox(publish("donors.eligibility.changed", donor.toString(), version, """
                {"donorId":"%s","userId":"user-%s","eligible":%s,"nextEligibleDate":null,"profileComplete":true}"""
                .formatted(donor, donor, eligible)).eventId());
    }

    private void consent(boolean granted, long version) {
        waitForTheInbox(publish("donors.consent." + (granted ? "granted" : "revoked"), donor.toString(), version,
                "{\"donorId\":\"%s\",\"purpose\":\"COMMUNICATIONS\"}".formatted(donor)).eventId());
    }

    private long messages() {
        List<String> kinds = jdbc.sql("SELECT kind FROM notification WHERE audiences @> ARRAY[?]::text[]")
                .param("donor:" + donor).query(String.class).list();
        assertThat(kinds).allMatch("CAN_DONATE_AGAIN"::equals);
        return kinds.size();
    }
}
