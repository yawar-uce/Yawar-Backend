package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bson.BsonTimestamp;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * Nothing in this database says when a donor booked, cancelled or donated (YAW-430). The ledger of ms-traceability
 * names the donor next to the instant of each of those events, so a time kept here would say which donors a campaign
 * invited, and with it their blood type.
 */
class AppointmentPrivacyIT extends ResultTests {

    private static final String APPOINTMENTS = "campaigns.appointments";
    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";
    private static final String DONATION = "appointments.donation.recorded";
    /** Far from the launch and from the clock: no date of the campaign can be taken for one of these. */
    private static final Instant BOOKING = NOW.plus(Duration.ofDays(3)).plusSeconds(3723).plusMillis(417);

    @Test
    void noDateNearAnyEventOfTheAppointmentIsStored() {
        List<UUID> donors = donors(2);
        Campaign campaign = everybodyGotTheInvitation(donors);
        UUID given = UUID.randomUUID();
        UUID dropped = UUID.randomUUID();
        List<Envelope> events = List.of(
                booked(given, donors.get(0), 0, BOOKING),
                donation(given, donors.get(0), 1, BOOKING.plusSeconds(7200)),
                booked(dropped, donors.get(1), 0, BOOKING.plusSeconds(14_400)),
                cancelled(dropped, donors.get(1), 1, BOOKING.plusSeconds(21_600), "DONOR"));

        events.forEach(event -> deliver(APPOINTMENTS, event));

        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 0, 2, 0, 1, 1));
        assertThat(all("appointments")).hasSize(2).allSatisfy(appointment ->
                assertThat(values(appointment)).as("no date, id of MongoDB or timestamp in %s", appointment.keySet())
                        .noneMatch(value -> value instanceof Date || value instanceof ObjectId
                                || value instanceof BsonTimestamp));
        for (String collection : mongo.getCollectionNames()) {
            if (collection.equals("inbox")) {
                continue;
            }
            for (Document document : all(collection)) {
                for (Object value : values(document)) {
                    if (value instanceof Date date) {
                        events.forEach(event -> assertThat(Duration.between(event.occurredAt(), date.toInstant()).abs())
                                .as("a date of %s near an event", collection).isGreaterThan(Duration.ofMinutes(1)));
                    }
                }
            }
        }
    }

    /** Whoever compares the database before and after sees one new document of an appointment, and nothing else. */
    @Test
    void anAppointmentEventTouchesNoOtherDocument_andItsInboxRowSaysNothing() {
        List<UUID> donors = donors(1);
        everybodyGotTheInvitation(donors);
        Map<String, List<Document>> before = snapshot();
        Envelope ofAnInvited = booked(UUID.randomUUID(), donors.get(0), 0, BOOKING);
        Envelope ofAStranger = booked(UUID.randomUUID(), UUID.randomUUID(), 0, BOOKING);

        deliver(APPOINTMENTS, ofAnInvited);
        deliver(APPOINTMENTS, ofAStranger);

        Map<String, List<Document>> after = snapshot();
        for (String collection : before.keySet()) {
            if (!collection.equals("appointments") && !collection.equals("inbox")) {
                assertThat(after.get(collection)).as(collection).isEqualTo(before.get(collection));
            }
        }
        assertThat(after.get("appointments")).hasSize(1);
        Document invited = inboxRow(ofAnInvited);
        Document stranger = inboxRow(ofAStranger);
        assertThat(invited.keySet()).isEqualTo(stranger.keySet());
        for (String member : invited.keySet()) {
            if (!member.equals("_id") && !member.equals("eventId")) {
                assertThat(invited.get(member)).as(member).isEqualTo(stranger.get(member));
            }
        }
        assertThat(after.get("appointments").get(0)).satisfies(appointment ->
                assertThat(values(appointment)).noneMatch(value -> value instanceof Date));
    }

    private Document inboxRow(Envelope event) {
        return all("inbox").stream().filter(row -> event.eventId().toString().equals(row.getString("eventId")))
                .findFirst().orElseThrow();
    }

    private Map<String, List<Document>> snapshot() {
        Map<String, List<Document>> snapshot = new LinkedHashMap<>();
        for (String collection : mongo.getCollectionNames()) {
            List<Document> documents = all(collection);
            documents.sort(Comparator.comparing(document -> String.valueOf(document.get("_id"))));
            snapshot.put(collection, documents);
        }
        return snapshot;
    }

    /** Every value of a document, however deep. */
    private static List<Object> values(Object value) {
        List<Object> values = new ArrayList<>();
        if (value instanceof Document document) {
            document.values().forEach(member -> values.addAll(values(member)));
        } else if (value instanceof List<?> list) {
            list.forEach(member -> values.addAll(values(member)));
        } else {
            values.add(value);
        }
        return values;
    }

    private Campaign everybodyGotTheInvitation(List<UUID> donors) {
        Campaign campaign = invited(BloodType.O_NEG, donors);
        donors.forEach(donor -> ended(campaign, donor, "SENT"));
        return campaign;
    }

    private Envelope booked(UUID appointment, UUID donor, long version, Instant at) {
        return event(BOOKED, appointment, version, at, place(appointment, donor));
    }

    private Envelope cancelled(UUID appointment, UUID donor, long version, Instant at, String reason) {
        return event(CANCELLED, appointment, version, at, place(appointment, donor).put("reason", reason));
    }

    private Envelope donation(UUID appointment, UUID donor, long version, Instant at) {
        ObjectNode payload = JSON.createObjectNode().put("donationId", UUID.randomUUID().toString())
                .put("appointmentId", appointment.toString()).put("donorId", donor.toString())
                .put("pointId", POINT.toString()).put("donatedAt", at.toString()).put("date", "2090-03-10");
        return event(DONATION, appointment, version, at, payload);
    }

    private static ObjectNode place(UUID appointment, UUID donor) {
        return JSON.createObjectNode().put("appointmentId", appointment.toString()).put("donorId", donor.toString())
                .put("slotId", UUID.randomUUID().toString()).put("pointId", POINT.toString()).put("date", "2090-03-10");
    }

    private static Envelope event(String type, UUID appointment, long version, Instant at, ObjectNode payload) {
        return new Envelope(UUID.randomUUID(), type, appointment.toString(), version, at, 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-appointments", payload);
    }
}
