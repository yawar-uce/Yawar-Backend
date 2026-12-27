package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.CampaignService;
import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.Message;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * How each invitation ended, as ms-notifications tells it with {@code campaigns.invitation-outcome} (YAW-411): only a
 * SENT one counts as invited and holds the donor for 30 days; the others free the donor at once.
 */
class InvitationOutcomesIT extends ResultTests {

    private static final Duration THIRTY_DAYS = Duration.ofDays(30);

    @Autowired CampaignService campaigns;

    @Test
    void aSentInvitationCountsAsInvitedAndHoldsTheDonorThirtyDaysFromThen() {
        List<UUID> donors = donors(3);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(3, 3, 0, 0, 0, 0));
        Instant sent = NOW.plus(Duration.ofHours(2));
        moveClockTo(sent);

        ended(campaign, donors.get(0), "SENT");

        assertThat(invitation(campaign, donors.get(0)).getString("state")).isEqualTo("SENT");
        assertThat(contact(donors.get(0)).getDate("freeAt")).isEqualTo(Date.from(sent.plus(THIRTY_DAYS)));
        assertThat(contact(donors.get(1)).getDate("freeAt")).as("the others wait as they did")
                .isEqualTo(Date.from(NOW.plus(THIRTY_DAYS)));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(3, 2, 1, 0, 0, 0));
    }

    @Test
    void whatDidNotGoOutIsNotAnInvitationAndFreesTheDonorAtOnce() {
        List<UUID> donors = donors(4);
        Campaign campaign = invited(BloodType.O_NEG, donors);

        ended(campaign, donors.get(0), "FAILED");
        ended(campaign, donors.get(1), "SKIPPED_CONSENT");
        ended(campaign, donors.get(2), "SKIPPED_OPT_OUT");

        assertThat(List.of(0, 1, 2)).extracting(i -> invitation(campaign, donors.get(i)).getString("state"))
                .containsExactly("FAILED", "SKIPPED_CONSENT", "SKIPPED_OPT_OUT");
        assertThat(all("contacts")).extracting(contact -> contact.getString("_id")).containsExactly(key(donors.get(3)));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(4, 1, 0, 3, 0, 0));
        // They did not spend their 30 days: another campaign may invite them today.
        Campaign next = invited(BloodType.A_POS, donors);
        assertThat(results.totals(next.id()).recipients()).isEqualTo(3);
    }

    @Test
    void anInvitationEndsOnce() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        Instant sent = NOW.plus(Duration.ofMinutes(5));
        moveClockTo(sent);
        UUID travelling = invitationId(campaign, donors.get(0));
        Envelope first = outcome(travelling, "SENT");

        deliver(COMMANDS, first);
        deliver(COMMANDS, first);
        moveClockTo(NOW.plus(Duration.ofDays(3)));
        deliver(COMMANDS, outcome(travelling, "SENT"));
        deliver(COMMANDS, outcome(travelling, "FAILED"));

        assertThat(invitation(campaign, donors.get(0)).getString("state")).isEqualTo("SENT");
        assertThat(contact(donors.get(0)).getDate("freeAt")).as("the 30 days start when it first went out")
                .isEqualTo(Date.from(sent.plus(THIRTY_DAYS)));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 1, 1, 0, 0, 0));
    }

    /** The command left while the campaign was being cancelled: what happened to it is what counts. */
    @Test
    void anOutcomeWinsOverAnInvitationThatWasCancelled() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        UUID went = invitationId(campaign, donors.get(0));
        UUID didNot = invitationId(campaign, donors.get(1));
        String storedWent = storedId(campaign, donors.get(0));
        String storedDidNot = storedId(campaign, donors.get(1));
        campaigns.cancel(campaign.id(), OptionalLong.of(campaign.version()));
        assertThat(invitationStored(storedWent).getString("state")).isEqualTo("CANCELLED");
        assertThat(all("contacts")).isEmpty();
        Instant sent = NOW.plus(Duration.ofMinutes(1));
        moveClockTo(sent);

        deliver(COMMANDS, outcome(went, "SENT"));
        deliver(COMMANDS, outcome(didNot, "SKIPPED_CONSENT"));

        assertThat(invitationStored(storedWent).getString("state")).isEqualTo("SENT");
        assertThat(invitationStored(storedDidNot).getString("state")).isEqualTo("SKIPPED_CONSENT");
        assertThat(contact(donors.get(0)).getDate("freeAt")).as("invited after all: held for 30 days")
                .isEqualTo(Date.from(sent.plus(THIRTY_DAYS)));
        assertThat(contact(donors.get(1))).isNull();
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 0, 1, 1, 0, 0));
    }

    /** A late SENT never shortens, nor takes over, the wait another campaign already gave the donor. */
    @Test
    void aLateOutcomeDoesNotTouchTheHoldOfAnotherCampaign() {
        List<UUID> donors = donors(1);
        Campaign first = invited(BloodType.O_NEG, donors);
        UUID invitation = invitationId(first, donors.get(0));
        String stored = storedId(first, donors.get(0));
        campaigns.cancel(first.id(), OptionalLong.of(first.version()));
        Instant later = NOW.plus(Duration.ofDays(2));
        moveClockTo(later);
        Campaign second = invited(BloodType.A_POS, donors);
        Envelope late = new Envelope(UUID.randomUUID(), OUTCOME, invitation.toString(), 1, NOW.plusSeconds(30), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-notifications", outcome(invitation, "SENT").payload());

        deliver(COMMANDS, late);

        assertThat(invitationStored(stored).getString("state")).isEqualTo("SENT");
        assertThat(contact(donors.get(0)).getDate("freeAt")).isEqualTo(Date.from(later.plus(THIRTY_DAYS)));
        assertThat(contact(donors.get(0)).getString("launchId")).isEqualTo(second.audience().requestId().toString());
    }

    @Test
    void aFailedOutcomeOfOneCampaignDoesNotFreeTheDonorAnotherOneHolds() {
        List<UUID> donors = donors(1);
        Campaign first = invited(BloodType.O_NEG, donors);
        UUID invitation = invitationId(first, donors.get(0));
        String stored = storedId(first, donors.get(0));
        campaigns.cancel(first.id(), OptionalLong.of(first.version()));
        Campaign second = invited(BloodType.A_POS, donors);

        deliver(COMMANDS, outcome(invitation, "FAILED"));

        assertThat(invitationStored(stored).getString("state")).isEqualTo("FAILED");
        assertThat(contact(donors.get(0)).getString("launchId")).isEqualTo(second.audience().requestId().toString());
    }

    /** The donor withdrew the permission meanwhile: the invitation belongs to nobody, and still counts. */
    @Test
    void theOutcomeOfAForgottenDonorStillCountsAndBringsNobodyBack() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        UUID invitation = invitationId(campaign, donors.get(0));
        String stored = storedId(campaign, donors.get(0));
        ObjectNode revoked = JSON.createObjectNode().put("donorId", donors.get(0).toString())
                .put("purpose", "COMMUNICATIONS").put("revokedAt", "2090-03-04T15:00:00Z");
        deliver("campaigns.donors", new Envelope(UUID.randomUUID(), "donors.consent.revoked", donors.get(0).toString(),
                7, Instant.now(), 1, "corr-" + UUID.randomUUID(), null, null, "ms-donors", revoked));

        deliver(COMMANDS, outcome(invitation, "SENT"));

        assertThat(invitationStored(stored).getString("state")).isEqualTo("SENT");
        assertThat(invitationStored(stored).containsKey("donorKey")).isFalse();
        assertThat(contact(donors.get(0))).isNull();
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 1, 1, 0, 0, 0));
    }

    @Test
    void anOutcomeOfAnInvitationNobodyKnowsChangesNothing() {
        List<UUID> donors = donors(1);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        drain(COMMANDS + ".dlq");

        deliver(COMMANDS, outcome(UUID.randomUUID(), "SENT"));

        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(1, 1, 0, 0, 0, 0));
        assertThat(rabbit.receive(COMMANDS + ".dlq", 500)).as("it is not a broken message").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"outcome\":\"SENT\"}",
        "{\"invitationId\":\"%s\"}",
        "{\"invitationId\":\"%s\",\"outcome\":\"DELIVERED\"}",
        "{\"invitationId\":\"%s\",\"outcome\":\"CANCELLED\"}",
        "{\"invitationId\":\"%s\",\"outcome\":\"PENDING\"}",
        "{\"invitationId\":\"%s\",\"outcome\":\"SENT\",\"donorId\":\"0b9d1f6e-5a55-4c0e-9d2b-7a1c7f1f2a10\"}",
        "{\"invitationId\":\"someone\",\"outcome\":\"SENT\"}"})
    void anOutcomeThatBreaksItsContractIsDeadLetteredAndChangesNothing(String payload) {
        List<UUID> donors = donors(1);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        UUID invitation = invitationId(campaign, donors.get(0));
        String stored = storedId(campaign, donors.get(0));
        drain(COMMANDS + ".dlq");
        Envelope broken = new Envelope(UUID.randomUUID(), OUTCOME, invitation.toString(), 1, clock.instant(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-notifications",
                JSON.readTree(payload.formatted(invitation)));

        deliver(COMMANDS, broken);

        Message dead = rabbit.receive(COMMANDS + ".dlq", 5000);
        assertThat(dead).as("dead-lettered").isNotNull();
        assertThat(codec.read(dead.getBody()).eventId()).isEqualTo(broken.eventId());
        assertThat(invitationStored(stored).getString("state")).isEqualTo("PENDING");
    }

    @Test
    void theOutcomeArrivesThroughTheBroker() throws Exception {
        List<UUID> donors = donors(1);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        UUID invitation = invitationId(campaign, donors.get(0));
        String stored = storedId(campaign, donors.get(0));

        rabbit.send("yawar.commands", OUTCOME, message(outcome(invitation, "SENT")));

        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (!"SENT".equals(invitationStored(stored).getString("state")) && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(invitationStored(stored).getString("state")).isEqualTo("SENT");
    }

    @Test
    void theClosedCampaignTellsHowManyWereInvited() {
        List<UUID> donors = donors(7);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        for (int i = 0; i < 6; i++) {
            ended(campaign, donors.get(i), i < 5 ? "SENT" : "FAILED");
        }

        campaigns.close(campaign.id(), OptionalLong.of(campaign.version()));

        List<JsonNode> closed = new ArrayList<>(outbox("campaigns.campaign.closed"));
        assertThat(closed).hasSize(1);
        assertThat(closed.getFirst().at("/totals/invited/value").asInt()).isEqualTo(5);
        assertThat(closed.getFirst().toString()).as("no donor in the event").doesNotContain(donors.get(0).toString(),
                key(donors.get(0)));
    }

    private void drain(String queue) {
        while (rabbit.receive(queue, 100) != null) {
            // left by an earlier test
        }
    }
}
