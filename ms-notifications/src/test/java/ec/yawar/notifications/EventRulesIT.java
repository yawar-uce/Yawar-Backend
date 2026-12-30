package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which event writes which message, and to whom. */
class EventRulesIT extends ApiIT {

    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";
    private static final String CRITICAL = "inventory.stock.critical";

    private final UUID appointment = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final UUID bank = UUID.randomUUID();
    private final String hospital = "hospital-" + request;

    @ParameterizedTest
    @CsvSource({"0,APPOINTMENT_BOOKED", "3,APPOINTMENT_RESCHEDULED"})
    void aBookingIsConfirmedToTheDonor(long version, String kind) {
        Donor donor = donor();
        handled(BOOKED, version, booked(donor.id(), """
                ,"startsAt":"2027-01-08T14:30:00Z","pointName":"Centro Norte","pointAddress":"Av. Prensa 1\""""));

        Map<String, Object> message = only("donor:" + donor.id());
        assertThat(message).containsEntry("kind", kind).containsEntry("link", "/donor/appointments");
        assertThat((String) message.get("body")).contains("viernes 8 de enero de 2027 a las 09:30 en Centro Norte, Av. Prensa 1");
    }

    @Test
    void aBookingFromBeforeTheNewMembersGivesTheDate() {
        Donor donor = donor();
        handled(BOOKED, 0, booked(donor.id(), ""));

        assertThat((String) only("donor:" + donor.id()).get("body")).isEqualTo("Te esperamos el viernes 8 de enero de 2027.");
    }

    @ParameterizedTest
    @CsvSource({"POINT_CLOSED,1", "DONOR,0", "RESCHEDULED,0", "SOMETHING_NEW,0"})
    void onlyAClosedPointIsToldToTheDonor(String reason, int messages) {
        Donor donor = donor();
        handled(CANCELLED, 1, booked(donor.id(), ",\"reason\":\"" + reason + "\""));

        assertThat(messages("donor:" + donor.id())).hasSize(messages)
                .allSatisfy(m -> assertThat(m).containsEntry("kind", "APPOINTMENT_CANCELLED"));
    }

    @Test
    void aDonationIsThanked() {
        Donor donor = donor();
        handled("appointments.donation.recorded", 1, """
                {"donationId":"%s","appointmentId":"%s","donorId":"%s","pointId":"%s","donatedAt":"2027-01-08T15:00:00Z",
                 "date":"2027-01-08"}""".formatted(UUID.randomUUID(), appointment, donor.id(), UUID.randomUUID()));

        assertThat(only("donor:" + donor.id())).containsEntry("kind", "DONATION_THANKS");
    }

    @Test
    void theSameEventThreeTimesIsOneMessage() {
        Donor donor = donor();
        Envelope event = envelope(BOOKED, appointment.toString(), 0, booked(donor.id(), ""));
        send(event);
        send(event);
        send(event);
        // Of another appointment: the contexts of other tests read the same queue, so this one can be handled first.
        handled(BOOKED, 0, booked(donor().id(), "").replace(appointment.toString(), UUID.randomUUID().toString()));

        only("donor:" + donor.id());
    }

    /** The registration can arrive later than the booking: the message waits in the inbox. */
    @Test
    void aDonorThatIsNotKnownYetHasTheirMessage() {
        UUID unknown = UUID.randomUUID();
        handled(BOOKED, 0, booked(unknown, ""));

        only("donor:" + unknown);
    }

    @Test
    void theDeletedAccountLosesItsInboxAndGetsNothingElse() {
        Donor donor = donor();
        handled(BOOKED, 0, booked(donor.id(), ""));
        donors.change(donor.id(), r -> r.erase());
        assertThat(messages("donor:" + donor.id())).isEmpty();

        handled(BOOKED, 1, booked(donor.id(), ""));
        assertThat(messages("donor:" + donor.id())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"reserved", "dispatched", "delivered", "rejected", "cancelled", "failed"})
    void everyStepOfARequestIsToldToItsHospital(String step) {
        handled("distribution.request." + step, 2, request(UUID.randomUUID()));

        Map<String, Object> message = only("hospital:" + hospital);
        assertThat(message).containsEntry("kind", "REQUEST_" + step.toUpperCase(java.util.Locale.ROOT))
                .containsEntry("link", "/staff/requests/" + request)
                .containsEntry("audiences", step.equals("failed") ? "hospital:" + hospital + ",role:logistics"
                        : "hospital:" + hospital);
    }

    @Test
    void aReservationIsToldOnceAndANewOneAgain() {
        UUID first = UUID.randomUUID();
        handled("distribution.request.reserved", 1, request(first));
        handled("distribution.request.reserved", 2, request(first));
        assertThat(messages("hospital:" + hospital)).hasSize(1);

        handled("distribution.request.reserved", 3, request(UUID.randomUUID()));
        assertThat(messages("hospital:" + hospital)).hasSize(2);
    }

    @Test
    void aBurstOfCriticalStocksOfABankIsOneMessageUnreadAgain() {
        handled(CRITICAL, 1, critical("O_NEG", "RBC", 2));
        Map<String, Object> message = stock("O-: quedan 2");
        jdbc.sql("INSERT INTO notification_read (notification_id, user_id, read_at) VALUES (?, 'someone', now())")
                .param(message.get("id")).update();

        handled(CRITICAL, 1, critical("A_POS", "PLASMA", 1));
        handled(CRITICAL, 2, critical("O_NEG", "RBC", 0));

        Map<String, Object> merged = stock("O-: quedan 0");
        assertThat(merged).containsEntry("id", message.get("id"))
                .containsEntry("audiences", "role:logistics,role:administrator");
        assertThat(((String) merged.get("body")).lines()).hasSize(3);
        assertThat(jdbc.sql("SELECT count(*) FROM notification_read WHERE notification_id = ?").param(message.get("id"))
                .query(Long.class).single()).isZero();
    }

    @Test
    void afterTheWindowThereIsANewMessage() {
        handled(CRITICAL, 1, critical("O_NEG", "RBC", 2));
        CLOCK.advance(Duration.ofMinutes(15));
        handled(CRITICAL, 2, critical("O_NEG", "RBC", 1));

        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE source LIKE ?").param("stock:" + bank + ":%")
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void twoBanksAreTwoMessagesAndABurstAtOnceIsStillOne() {
        for (String component : List.of("RBC", "PLASMA", "PLATELETS", "WHOLE_BLOOD")) {
            publish(CRITICAL, UUID.randomUUID().toString(), 1, critical("B_NEG", component, 1));
        }
        handled(CRITICAL, 1, critical("O_NEG", "RBC", 2).replace(bank.toString(), UUID.randomUUID().toString()));

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(((String) stock("B-").get("body")).lines()).hasSize(5));
    }

    /** n8n already tells about the cold chain. */
    @Test
    void theColdChainIsNotListenedTo() throws Exception {
        var bindings = RABBIT.execInContainer("rabbitmqctl", "list_bindings", "routing_key").getStdout();

        assertThat(bindings).contains(BOOKED, CRITICAL, "distribution.request.failed").doesNotContain("coldchain");
    }

    @Test
    void aBrokenEventGoesToTheDeadLettersAndTheNextOneIsHandled() {
        publish(BOOKED, appointment.toString(), 0, "{\"donorId\":\"no\"}");
        Donor donor = donor();
        handled(BOOKED, 0, booked(donor.id(), ""));

        only("donor:" + donor.id());
        await().atMost(PATIENCE).until(() -> rabbit.receive("notifications.appointments.dlq") != null);
    }

    private void handled(String type, long version, String payload) {
        waitForTheInbox(publish(type, UUID.randomUUID().toString(), version, payload).eventId());
    }

    private String booked(UUID donor, String more) {
        return """
                {"appointmentId":"%s","donorId":"%s","slotId":"%s","pointId":"%s","date":"2027-01-08"%s}"""
                .formatted(appointment, donor, UUID.randomUUID(), UUID.randomUUID(), more);
    }

    private String request(UUID reservation) {
        return """
                {"requestId":"%s","hospitalCode":"%s","bloodType":"O_NEG","component":"RBC","quantity":2,
                 "priority":"URGENT","reservationId":"%s"}""".formatted(request, hospital, reservation);
    }

    private String critical(String type, String component, int available) {
        return """
                {"bankId":"%s","bloodType":"%s","component":"%s","available":%d,"minimum":5}"""
                .formatted(bank, type, component, available);
    }

    private Map<String, Object> only(String audience) {
        List<Map<String, Object>> all = messages(audience);
        assertThat(all).hasSize(1);
        return all.getFirst();
    }

    private List<Map<String, Object>> messages(String audience) {
        return jdbc.sql("SELECT id, kind, title, body, link, array_to_string(audiences, ',') AS audiences "
                + "FROM notification WHERE audiences @> ARRAY[?]::text[]").param(audience).query().listOfRows();
    }

    private Map<String, Object> stock(String text) {
        List<Map<String, Object>> all = jdbc.sql("SELECT id, body, array_to_string(audiences, ',') AS audiences "
                + "FROM notification WHERE source LIKE ? AND body LIKE ?").param("stock:" + bank + ":%")
                .param("%" + text + "%").query().listOfRows();
        assertThat(all).hasSize(1);
        return all.getFirst();
    }
}
