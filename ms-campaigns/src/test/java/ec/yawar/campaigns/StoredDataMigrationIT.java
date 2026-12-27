package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.infrastructure.persistence.StoredDataMigration;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * What a database holds from before YAW-430 is cleaned when the service starts: the appointments lose the instant of
 * their booking and move to a clustered collection, and the invitations get an id of their own and lose the instant of
 * their outcome. The totals stay, and running it again changes nothing. The old shapes are written here by hand, as
 * the code before YAW-430 stored them.
 */
class StoredDataMigrationIT extends ResultTests {

    private static final Instant BOOKED_AT = NOW.minus(Duration.ofDays(3)).plusMillis(417);

    @Autowired StoredDataMigration migration;

    @Test
    void whatWasStoredBeforeLosesEveryInstant_andTheTotalsStay() {
        List<UUID> donors = donors(6);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        String campaignId = campaign.id().toString();
        // Six invitations as they were: the id that travels is the _id, and an ended one says when.
        List<String> oldIds = new ArrayList<>();
        String[] states = {"SENT", "SENT", "SENT", "PENDING", "PENDING", "SENT"};
        List<Document> current = donors.stream().map(donor -> invitation(campaign, donor)).toList();
        mongo.getCollection("invitations").deleteMany(new Document());
        for (int i = 0; i < current.size(); i++) {
            Document old = new Document("_id", current.get(i).getString("publicId")).append("campaignId", campaignId)
                    .append("donorKey", key(donors.get(i))).append("state", states[i])
                    .append("createdAt", Date.from(NOW));
            if (!"PENDING".equals(states[i])) {
                old.append("endedAt", Date.from(NOW.plusSeconds(40 + i)));
            }
            oldIds.add(old.getString("_id"));
            mongo.getCollection("invitations").insertOne(old);
        }
        // The second and the third donor were forgotten; the fifth invitation is older than a day.
        unset("invitations", oldIds.get(1), "donorKey");
        unset("invitations", oldIds.get(2), "donorKey");
        mongo.getCollection("invitations").updateOne(new Document("_id", oldIds.get(4)),
                new Document("$set", new Document("createdAt", Date.from(NOW.minus(Duration.ofHours(25))))));
        // The appointments as they were, in an ordinary collection.
        mongo.getCollection("appointments").drop();
        List<Document> appointments = List.of(
                appointment("followed", 0, "BOOKED", true, oldIds.get(0), campaignId),
                appointment("forgotten-donated", Long.MAX_VALUE, "DONATED", true, oldIds.get(1), campaignId),
                appointment("forgotten-cancelled", 2, "CANCELLED", true, oldIds.get(2), campaignId),
                appointment("counts-for-nothing", 0, "BOOKED", true, null, null),
                appointment("no-booking-yet", 3, "CANCELLED", false, null, null),
                appointment("second-of-the-first", Long.MAX_VALUE, "DONATED", true, oldIds.get(0), campaignId));
        mongo.getCollection("appointments").insertMany(appointments);
        Totals before = results.totals(campaign.id());
        assertThat(before).isEqualTo(new Totals(6, 2, 4, 0, 2, 2));
        moveClockTo(NOW.plus(Duration.ofHours(1)));

        migration.run();

        assertThat(results.totals(campaign.id())).isEqualTo(before);
        // No instant of a booking or of an outcome is left, and no id that travelled, but the one still awaited.
        assertThat(all("appointments")).hasSize(3).allSatisfy(stored -> {
            assertThat(stored.values()).noneMatch(Date.class::isInstance);
            assertThat(stored.containsKey("bookedAt")).isFalse();
            assertThat(oldIds).noneMatch(stored.toJson()::contains);
        });
        assertThat(all("invitations")).hasSize(6).allSatisfy(stored -> {
            assertThat(stored.keySet()).contains("publicId").doesNotContain("endedAt");
            assertThat(oldIds).doesNotContain(stored.getString("_id"));
            assertThat(UUID.fromString(stored.getString("_id")).version()).isEqualTo(4);
        });
        assertThat(all("invitations")).extracting(stored -> stored.getString("publicId"))
                .containsExactlyInAnyOrder(oldIds.get(3), null, null, null, null, null);
        // The one still followed keeps its key, gets the key of its donor and can never be decided again.
        Document followed = all("appointments").stream().filter(stored -> "followed".equals(stored.getString("_id")))
                .findFirst().orElseThrow();
        assertThat(followed.keySet()).containsExactlyInAnyOrder("_id", "version", "state", "bookedVersion", "donorKey",
                "invitationId", "campaignId");
        assertThat(followed.getLong("bookedVersion")).isEqualTo(Long.MIN_VALUE);
        assertThat(followed.getString("donorKey")).isEqualTo(key(donors.get(0)));
        assertThat(invitationStored(followed.getString("invitationId")).getString("donorKey"))
                .isEqualTo(key(donors.get(0)));
        // Of a donor already forgotten only a tally is left; what counted for nothing is gone.
        assertThat(all("appointments")).filteredOn(stored -> !stored.containsKey("version")).hasSize(1)
                .allSatisfy(tally -> {
                    assertThat(tally.keySet()).containsExactlyInAnyOrder("_id", "state", "invitationId", "campaignId");
                    assertThat(UUID.fromString(tally.getString("_id")).version()).isEqualTo(4);
                    assertThat(tally.getString("state")).isEqualTo("DONATED");
                });
        // Clustered, with its indexes, and nothing of the move is left behind.
        Document options = mongo.getDb().listCollections().filter(new Document("name", "appointments")).first()
                .get("options", Document.class);
        assertThat(options.containsKey("clusteredIndex")).isTrue();
        assertThat(mongo.getCollectionNames()).doesNotContain("appointments_clustered");
        assertThat(mongo.indexOps("appointments").getIndexInfo()).extracting(index -> index.getName())
                .contains("ix_appointment_campaign_state", "ix_appointment_donor", "ix_appointment_related_campaign");

        // Again: nothing changes.
        List<Document> appointmentsAfter = all("appointments");
        List<Document> invitationsAfter = all("invitations");
        migration.run();
        assertThat(all("appointments")).containsExactlyInAnyOrderElementsOf(appointmentsAfter);
        assertThat(all("invitations")).containsExactlyInAnyOrderElementsOf(invitationsAfter);

        // The outcome still awaited finds its invitation, by the id it travelled with.
        deliver(COMMANDS, outcome(UUID.fromString(oldIds.get(3)), "SENT"));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(6, 1, 5, 0, 2, 2));
    }

    private Document appointment(String key, long version, String state, boolean booked, String invitationId,
                                 String campaignId) {
        Document old = new Document("_id", key).append("version", version).append("state", state);
        if (booked) {
            old.append("bookedAt", Date.from(BOOKED_AT));
        }
        if (invitationId != null) {
            old.append("invitationId", invitationId).append("campaignId", campaignId);
        }
        return old;
    }

    private void unset(String collection, String id, String member) {
        mongo.getCollection(collection).updateOne(new Document("_id", id),
                new Document("$unset", new Document(member, "")));
    }
}
