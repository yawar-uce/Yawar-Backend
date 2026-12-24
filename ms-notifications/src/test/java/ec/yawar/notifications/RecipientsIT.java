package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The donors as this service knows them, fed by the events of ms-donors through RabbitMQ. */
class RecipientsIT extends AbstractNotificationsIT {

    private final UUID donor = UUID.randomUUID();
    private final String user = "user-" + donor;

    @Test
    void theEventsOfADonorBuildItsRow() {
        publish("donors.eligibility.changed", donor.toString(), 0, eligibility(user, true));
        publish("donors.donor.registered", donor.toString(), 0, registered("DATA_PROCESSING", "COMMUNICATIONS"));
        waitFor("eligible IS TRUE AND communications AND user_id = '" + user + "'");

        publish("donors.consent.revoked", donor.toString(), 4, consent("COMMUNICATIONS"));
        waitFor("NOT communications AND NOT erased");

        publish("donors.consent.granted", donor.toString(), 5, consent("COMMUNICATIONS"));
        waitFor("communications");
    }

    @Test
    void withoutCommunicationsAmongTheFirstConsentsItIsNotGranted() {
        publish("donors.donor.registered", donor.toString(), 0, registered("DATA_PROCESSING"));
        waitFor("NOT communications AND consent_version = 0");
    }

    @Test
    void anOldOrRepeatedEventChangesNothing() {
        publish("donors.eligibility.changed", donor.toString(), 7, eligibility(user, false));
        waitFor("eligible IS FALSE");
        var old = envelope("donors.eligibility.changed", donor.toString(), 6, eligibility("somebody-else", true));
        send(old);
        send(old);
        waitForTheInbox(old.eventId());

        assertThat(row()).containsEntry("user_id", user).containsEntry("eligible", false);
    }

    @Test
    void whoDeletesTheAccountLeavesNothingAndALateEventDoesNotBringItBack() {
        publish("donors.eligibility.changed", donor.toString(), 0, eligibility(user, true));
        waitFor("user_id IS NOT NULL");
        publish("donors.consent.revoked", donor.toString(), 9, consent("DATA_PROCESSING"));
        waitFor("erased");
        var late = envelope("donors.eligibility.changed", donor.toString(), 10, eligibility(user, true));
        send(late);
        waitForTheInbox(late.eventId());

        assertThat(row()).containsEntry("user_id", null).containsEntry("eligible", null).containsEntry("erased", true);
        assertThat(everything()).doesNotContain(user);
    }

    @Test
    void theRevocationMayArriveBeforeTheRegistration() {
        publish("donors.consent.revoked", donor.toString(), 9, consent("DATA_PROCESSING"));
        waitFor("erased");
        var late = envelope("donors.donor.registered", donor.toString(), 0, registered("DATA_PROCESSING", "COMMUNICATIONS"));
        send(late);
        waitForTheInbox(late.eventId());

        assertThat(row()).containsEntry("erased", true).containsEntry("communications", false);
    }

    /** The identity provider can give the same user to a new donor: the token must lead to one row only. */
    @Test
    void aUserThatMovesToAnotherDonorLeavesTheFirstOne() {
        publish("donors.eligibility.changed", donor.toString(), 0, eligibility(user, true));
        waitFor("user_id IS NOT NULL");
        UUID other = UUID.randomUUID();
        publish("donors.eligibility.changed", other.toString(), 0,
                eligibility(user, true).replace("{\"donorId\":\"" + donor, "{\"donorId\":\"" + other));

        waitFor("user_id IS NULL");
        assertThat(jdbc.sql("SELECT donor_id FROM recipient WHERE user_id = ?").param(user).query(UUID.class).list())
                .containsExactly(other);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"donorId\":\"no\"}", "{\"donorId\":\"DONOR\"}",
            "{\"donorId\":\"DONOR\",\"userId\":7,\"eligible\":true}", "{\"donorId\":\"DONOR\",\"eligible\":\"yes\"}"})
    void aMessageThatDoesNotFitGoesToTheDeadLetterQueueAtOnce(String payload) {
        var bad = envelope("donors.eligibility.changed", donor.toString(), 1, payload.replace("DONOR", donor.toString()));
        send(bad);

        await().atMost(PATIENCE).untilAsserted(() -> {
            var dead = rabbit.receive("notifications.donors.dlq");
            assertThat(dead).isNotNull();
            assertThat(new String(dead.getBody())).contains(bad.eventId().toString());
        });
        assertThat(jdbc.sql("SELECT count(*) FROM recipient WHERE donor_id = ?").param(donor).query(Long.class)
                .single()).isZero();
    }

    private String registered(String... purposes) {
        return "{\"donorId\":\"%s\",\"registrationSource\":\"PASSWORD\",\"consentPurposes\":[\"%s\"],\"policyVersion\":\"1\","
                .formatted(donor, String.join("\",\"", purposes)) + "\"registeredAt\":\"2026-12-23T10:00:00Z\"}";
    }

    private String consent(String purpose) {
        return "{\"donorId\":\"%s\",\"purpose\":\"%s\"}".formatted(donor, purpose);
    }

    private String eligibility(String userId, boolean eligible) {
        return "{\"donorId\":\"%s\",\"userId\":\"%s\",\"eligible\":%s,\"nextEligibleDate\":null,\"profileComplete\":true}"
                .formatted(donor, userId, eligible);
    }

    private void waitFor(String condition) {
        await().atMost(PATIENCE).until(() -> jdbc.sql("SELECT count(*) FROM recipient WHERE donor_id = ? AND " + condition)
                .param(donor).query(Long.class).single() == 1);
    }

    private Map<String, Object> row() {
        return jdbc.sql("SELECT * FROM recipient WHERE donor_id = ?").param(donor).query().singleRow();
    }

    /** Every row of every table of the service, as text. */
    private String everything() {
        List<String> tables = jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = "
                + "current_schema() AND table_type = 'BASE TABLE'").query(String.class).list();
        StringBuilder all = new StringBuilder();
        for (String table : tables) {
            jdbc.sql("SELECT t::text FROM \"" + table + "\" t").query(String.class).list().forEach(all::append);
        }
        return all.toString();
    }
}
