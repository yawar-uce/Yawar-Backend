package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Texts;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/**
 * The switch of the invitations of campaigns in the settings of a donor. It is on until the donor turns it off, it can
 * be turned on again in the same place, and it is about the invitations alone.
 */
class InvitationSwitchIT extends InvitationTests {

    private static final String SETTINGS = BASE + "/settings";

    @Autowired Messages messages;

    @Test
    void theInvitationsAreOnUntilTheDonorTurnsThemOff() throws Exception {
        Donor donor = withEmail();
        MockHttpServletResponse first = call(get(SETTINGS), donor.token());
        assertThat(settings(first).path("campaignInvitations").isBoolean()).isTrue();
        assertThat(settings(first).path("campaignInvitations").asBoolean()).isTrue();

        MockHttpServletResponse off = call(change("\"campaignInvitations\":false", first.getHeader("ETag")),
                donor.token());
        assertThat(off.getStatus()).isEqualTo(200);
        assertThat(settings(off).path("campaignInvitations").asBoolean(true)).isFalse();
        assertThat(off.getHeader("ETag")).as("it is another version").isNotEqualTo(first.getHeader("ETag"));
        assertThat(json(200, get(SETTINGS), donor.token()).path("campaignInvitations").asBoolean(true)).isFalse();

        MockHttpServletResponse on = call(change("\"campaignInvitations\":true", off.getHeader("ETag")),
                donor.token());
        assertThat(on.getStatus()).isEqualTo(200);
        assertThat(settings(on).path("campaignInvitations").asBoolean(false)).isTrue();
    }

    /** The clients written before the switch send the channel alone. */
    @Test
    void aChangeThatDoesNotNameTheSwitchLeavesItAsItWas() throws Exception {
        Donor donor = turnedOff(withEmail());
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");

        MockHttpServletResponse changed = call(body(put(SETTINGS).header("If-Match", etag), "{\"channel\":\"PUSH\"}"),
                donor.token());

        assertThat(changed.getStatus()).isEqualTo(200);
        assertThat(settings(changed).path("channel").asString()).isEqualTo("PUSH");
        assertThat(settings(changed).path("campaignInvitations").asBoolean(true)).isFalse();
    }

    @Test
    void theSwitchIsChangedWithTheVersionThatWasRead() throws Exception {
        Donor donor = withEmail();
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");
        assertThat(call(change("\"campaignInvitations\":false", etag), donor.token()).getStatus()).isEqualTo(200);

        problem(412, "stale-settings", change("\"campaignInvitations\":true", etag), donor.token());
        assertThat(json(200, get(SETTINGS), donor.token()).path("campaignInvitations").asBoolean(true)).isFalse();
        JsonNode wrong = problem(400, "invalid-request", change("\"campaignInvitations\":\"no\"", "\"1\""),
                donor.token());
        assertThat(wrong.path("fields").valueStream().map(JsonNode::asString)).containsExactly("campaignInvitations");
    }

    @Test
    void whoTurnedThemOffIsNotInvited() throws Exception {
        Donor donor = turnedOff(withEmail());
        long before = messages(donor);
        Command command = invite(donor);
        sender.run();

        assertThat(outcomes(command)).containsExactly("SKIPPED_OPT_OUT");
        assertThat(messages(donor)).isEqualTo(before);
        assertThat(deliveries(donor)).isEmpty();
        assertThat(mails(donor)).isEmpty();
    }

    /** It is looked at again right before the invitation goes out. */
    @Test
    void turnedOffBeforeItGoesOutStopsTheInvitation() throws Exception {
        Donor donor = withEmail();
        Command command = invite(donor);
        turnedOff(donor);

        sender.run();

        assertThat(mails(donor)).isEmpty();
        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "CANCELLED");
        assertThat(outcomes(command)).containsExactly("SKIPPED_OPT_OUT");
    }

    @Test
    void turnedOnAgainTheNextInvitationArrives() throws Exception {
        Donor donor = turnedOff(withEmail());
        Command refused = invite(donor);
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");
        assertThat(call(change("\"campaignInvitations\":true", etag), donor.token()).getStatus()).isEqualTo(200);

        Command command = invite(donor);
        sender.run();

        onlyMail(donor);
        assertThat(outcomes(command)).containsExactly("SENT");
        assertThat(outcomes(refused)).containsExactly("SKIPPED_OPT_OUT");
    }

    /** Without the consent the answer is the consent, whatever the switch says. */
    @Test
    void theConsentComesBeforeTheSwitch() throws Exception {
        Donor donor = turnedOff(withEmail());
        donors.change(donor.id(), r -> r.withCommunications(false, 7));

        assertThat(outcomes(invite(donor))).containsExactly("SKIPPED_CONSENT");
    }

    @Test
    void theSwitchTouchesNeitherTheConsentNorTheOtherMessages() throws Exception {
        Donor donor = turnedOff(withEmail());

        JsonNode settings = json(200, get(SETTINGS), donor.token());
        assertThat(settings.at("/consents/communications").asBoolean()).isTrue();
        assertThat(jdbc.sql("SELECT communications FROM recipient WHERE donor_id = ?").param(donor.id())
                .query(Boolean.class).single()).isTrue();

        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.donationThanks(LocalDate.of(2027, 1, 8)));
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), Texts.canDonateAgain());
        sender.run();
        assertThat(mails(donor)).hasSize(2);
    }

    @Test
    void theDeletedAccountLeavesNoSwitchBehind() throws Exception {
        Donor donor = turnedOff(withEmail());
        assertThat(switches(donor)).isEqualTo(1);

        donors.change(donor.id(), r -> r.erase());

        assertThat(switches(donor)).isZero();
    }

    private long switches(Donor donor) {
        return jdbc.sql("SELECT count(*) FROM campaign_opt_out WHERE donor_id = ?").param(donor.id())
                .query(Long.class).single();
    }

    private Donor turnedOff(Donor donor) throws Exception {
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");
        MockHttpServletResponse off = call(change("\"campaignInvitations\":false", etag), donor.token());
        assertThat(off.getStatus()).as(off.getContentAsString()).isEqualTo(200);
        assertThat(settings(off).path("campaignInvitations").asBoolean(true)).isFalse();
        return donor;
    }

    private JsonNode settings(MockHttpServletResponse response) throws Exception {
        return codec.mapper().readTree(response.getContentAsString());
    }

    private static MockHttpServletRequestBuilder change(String member, String etag) {
        return body(put(SETTINGS).header("If-Match", etag), "{\"channel\":\"EMAIL\"," + member + "}");
    }
}
