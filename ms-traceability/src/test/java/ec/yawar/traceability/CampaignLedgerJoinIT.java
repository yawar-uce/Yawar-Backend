package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * With the whole ledger in hand nobody joins a donor with a campaign (YAW-412). A campaign asks for one blood type, so
 * "this donor was invited by that campaign" would tell the blood type of a person, which never leaves ms-donors.
 *
 * <p>The story of one campaign is recorded as the services publish it on {@code yawar.events}: the events of the
 * campaign name no donor, and what carries a donor to ms-donors and ms-notifications travels as commands, which the
 * ledger never sees, in a conversation of its own (pinned where they are produced: {@code LaunchPagesIT} of
 * ms-campaigns and {@code InvitationsIT} of ms-notifications, whose invitations publish no event). Then every key the
 * ledger keeps is followed: the id of the event, the aggregate, the {@code correlationId} and any id inside a payload.
 * The ledger keeps no {@code causationId}. The donation point is left out on purpose: it is a public place that the
 * campaign and everybody who books there share, and it names nobody.
 */
class CampaignLedgerJoinIT extends AbstractTraceabilityIT {

    private static final Pattern ID =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final UUID campaign = UUID.randomUUID();
    private final UUID point = UUID.randomUUID();
    private final List<UUID> donors = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    private final List<Envelope> story = new ArrayList<>();

    @BeforeEach
    void recordTheStoryOfACampaign() {
        emptyTheLedger();
        String launch = "corr-" + UUID.randomUUID();
        // The donors exist before the campaign, each in the conversation of their own request.
        donors.forEach(donor -> tell("donors.donor.registered", donor.toString(), 1, null,
                "{\"donorId\":\"%s\"}".formatted(donor)));
        tell("campaigns.campaign.launched", campaign.toString(), 4, launch, """
                {"campaignId":"%s","origin":"MANUAL","demo":false,"bloodType":"O_NEG","pointId":"%s",
                 "templateId":"URGENT_NEED","launchedAt":"2027-01-11T14:00:00Z","closesAt":"2027-01-25T14:00:00Z"}"""
                .formatted(campaign, point));
        // An invited donor books, moves and donates: the events of ms-appointments, in the conversations of the donor
        // and of the staff. Their reminder is a message of ms-notifications in the conversation of the booking.
        UUID appointment = UUID.randomUUID();
        String booking = "corr-" + UUID.randomUUID();
        tell("appointments.appointment.booked", appointment.toString(), 0, booking, place(appointment, donors.get(0)));
        tell("notifications.notification.sent", UUID.randomUUID().toString(), 1, booking,
                "{\"notificationId\":\"%s\",\"donorId\":\"%s\",\"kind\":\"APPOINTMENT_BOOKED\",\"channel\":\"EMAIL\"}"
                        .formatted(UUID.randomUUID(), donors.get(0)));
        tell("appointments.appointment.cancelled", appointment.toString(), 1, null,
                place(appointment, donors.get(0)).replace("}", ",\"reason\":\"RESCHEDULED\"}"));
        tell("appointments.appointment.booked", appointment.toString(), 1, null, place(appointment, donors.get(0)));
        tell("appointments.donation.recorded", appointment.toString(), 2, null, """
                {"donationId":"%s","appointmentId":"%s","donorId":"%s","pointId":"%s",
                 "donatedAt":"2027-01-14T15:00:00Z","date":"2027-01-14"}"""
                .formatted(UUID.randomUUID(), appointment, donors.get(0), point));
        // Another one says no more: the consent, in ms-donors.
        tell("donors.consent.revoked", donors.get(1).toString(), 3, null,
                "{\"donorId\":\"%s\",\"purpose\":\"COMMUNICATIONS\",\"revokedAt\":\"2027-01-12T09:00:00Z\"}"
                        .formatted(donors.get(1)));
        // The campaign ends by its date, in a conversation the service starts.
        tell("campaigns.campaign.closed", campaign.toString(), 5, null, """
                {"campaignId":"%s","origin":"MANUAL","demo":false,"bloodType":"O_NEG","pointId":"%s",
                 "launchedAt":"2027-01-11T14:00:00Z","closedAt":"2027-01-25T14:00:00Z","closeReason":"EXPIRED",
                 "totals":{"invited":{"value":null,"masked":true},"appointments":{"value":null,"masked":true},
                           "donations":{"value":null,"masked":true}}}"""
                .formatted(campaign, point));
    }

    @Test
    void theEventsOfACampaignAreRecorded() {
        List<LedgerEntry> ledger = wholeLedger();

        assertThat(ledger).extracting(row -> row.event().eventType())
                .contains("campaigns.campaign.launched", "campaigns.campaign.closed");
        assertTheChainIsWhole();
    }

    @Test
    void noKeyOfTheLedgerJoinsADonorWithACampaign() {
        List<LedgerEntry> ledger = wholeLedger();

        assertThat(joins(ledger)).as("events that name a donor and can be reached from the campaign").isEmpty();
        assertThat(ledger).as("the campaign is in the ledger at all").anySatisfy(row ->
                assertThat(row.event().payload()).contains(campaign.toString()));
        // No other key to follow: what caused an event is not kept.
        assertThat(jdbc.sql("SELECT column_name FROM information_schema.columns WHERE table_name = 'event_ledger'")
                .query(String.class).list()).isNotEmpty().noneMatch(column -> column.contains("causation"));
    }

    /** The check finds a join when there is one: a single event of a donor in the conversation of the launch. */
    @Test
    void anEventOfADonorInTheConversationOfTheLaunchWouldBeAJoin() {
        String launch = story.stream().filter(event -> event.eventType().equals("campaigns.campaign.launched"))
                .findFirst().orElseThrow().correlationId();
        tell("notifications.notification.sent", UUID.randomUUID().toString(), 1, launch,
                "{\"notificationId\":\"%s\",\"donorId\":\"%s\",\"kind\":\"CAMPAIGN_INVITATION\",\"channel\":\"EMAIL\"}"
                        .formatted(UUID.randomUUID(), donors.get(2)));

        // That event, and through the donor it names every other event of that donor: nobody else.
        assertThat(joins(wholeLedger())).hasSize(2).allSatisfy(row ->
                assertThat(row.event().payload()).contains(donors.get(2).toString()));
    }

    /** And so would an id of the campaign inside an event of a donor. */
    @Test
    void anIdOfTheCampaignInAnEventOfADonorWouldBeAJoin() {
        tell("appointments.appointment.booked", UUID.randomUUID().toString(), 0, null,
                place(UUID.randomUUID(), donors.get(2)).replace("}", ",\"campaignId\":\"%s\"}".formatted(campaign)));

        assertThat(joins(wholeLedger())).isNotEmpty();
    }

    /** The rows that name a donor and are reached from the campaign through the keys the ledger keeps. */
    private List<LedgerEntry> joins(List<LedgerEntry> ledger) {
        Map<LedgerEntry, Set<String>> keys = new HashMap<>();
        for (LedgerEntry row : ledger) {
            Set<String> found = new LinkedHashSet<>();
            found.add(row.event().eventId().toString());
            found.add(row.event().aggregateId());
            if (row.event().correlationId() != null) {
                found.add(row.event().correlationId());
            }
            Matcher ids = ID.matcher(row.event().payload());
            while (ids.find()) {
                found.add(ids.group().toLowerCase());
            }
            found.remove(point.toString());
            keys.put(row, found);
        }
        Set<String> reached = new HashSet<>(Set.of(campaign.toString()));
        Set<LedgerEntry> ofTheCampaign = new HashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (LedgerEntry row : ledger) {
                if (!ofTheCampaign.contains(row) && keys.get(row).stream().anyMatch(reached::contains)) {
                    ofTheCampaign.add(row);
                    reached.addAll(keys.get(row));
                    grew = true;
                }
            }
        }
        return ledger.stream().filter(ofTheCampaign::contains)
                .filter(row -> donors.stream().anyMatch(donor -> keys.get(row).contains(donor.toString()))).toList();
    }

    /** Waits until the ledger holds the whole story, and gives it. */
    private List<LedgerEntry> wholeLedger() {
        List<LedgerEntry> ledger = rows();
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (ledger.size() < story.size() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            ledger = rows();
        }
        assertThat(ledger).as("every event of the story is in the ledger").extracting(row -> row.event().eventId())
                .containsExactlyInAnyOrderElementsOf(story.stream().map(Envelope::eventId).toList());
        return ledger;
    }

    private void tell(String type, String aggregateId, long version, String correlationId, String payload) {
        Envelope event = new Envelope(UUID.randomUUID(), type, aggregateId, version, Instant.now(), 1,
                correlationId == null ? "corr-" + UUID.randomUUID() : correlationId, null, null,
                "ms-" + type.substring(0, type.indexOf('.')), codec.mapper().readTree(payload));
        story.add(event);
        send(event);
    }

    private String place(UUID appointment, UUID donor) {
        return "{\"appointmentId\":\"%s\",\"donorId\":\"%s\",\"slotId\":\"%s\",\"pointId\":\"%s\",\"date\":\"2027-01-14\"}"
                .formatted(appointment, donor, UUID.randomUUID(), point);
    }
}
