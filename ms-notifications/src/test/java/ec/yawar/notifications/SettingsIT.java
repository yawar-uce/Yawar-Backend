package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

/** {@code /settings} and the address that comes in the token. */
class SettingsIT extends ApiIT {

    private static final String SETTINGS = BASE + "/settings";

    @Test
    void theDonorSeesEverythingThatIsStored() throws Exception {
        Donor donor = donor();
        donors.change(donor.id(), r -> r.withCommunications(true, 1));

        MockHttpServletResponse response = call(get(SETTINGS), donor.token());

        JsonNode settings = codec.mapper().readTree(response.getContentAsString());
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getHeader("ETag")).isEqualTo("\"" + settings.path("version").asLong() + "\"");
        assertThat(settings.path("donorId").asString()).isEqualTo(donor.id().toString());
        assertThat(settings.path("channel").asString()).isEqualTo("EMAIL");
        assertThat(settings.path("effectiveChannel").asString()).isEqualTo("EMAIL");
        assertThat(settings.path("email").asString()).isEqualTo(donor.email());
        assertThat(settings.at("/telegram/linked").asBoolean()).isFalse();
        assertThat(settings.at("/consents/dataProcessing").asBoolean()).isTrue();
        assertThat(settings.at("/consents/communications").asBoolean()).isTrue();
        assertThat(settings.path("eligible").asBoolean()).isTrue();
        assertThat(settings.path("appointments").isArray()).isTrue();
    }

    @Test
    void anAddressThatIsNotVerifiedIsNotUsed() throws Exception {
        Donor donor = donor();

        JsonNode settings = json(200, get(SETTINGS), donor.token("other@example.com", false));

        assertThat(settings.path("email").isNull()).isTrue();
        assertThat(settings.path("effectiveChannel").isNull()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM contact WHERE donor_id = ? AND email IS NOT NULL").param(donor.id())
                .query(Long.class).single()).isZero();
    }

    @Test
    void theAddressFollowsTheAccountAndIsStoredEncrypted() throws Exception {
        Donor donor = donor();
        json(200, get(SETTINGS), donor.token());

        assertThat(json(200, get(SETTINGS), donor.token("new-" + donor.email(), true)).path("email").asString())
                .isEqualTo("new-" + donor.email());
        String stored = jdbc.sql("SELECT encode(email, 'escape') || c::text FROM contact c WHERE donor_id = ?")
                .param(donor.id()).query(String.class).single();
        assertThat(stored).doesNotContain("example.com");
    }

    @Test
    void readingAgainWritesNothing() throws Exception {
        Donor donor = donor();
        long version = json(200, get(SETTINGS), donor.token()).path("version").asLong();

        assertThat(json(200, get(SETTINGS), donor.token()).path("version").asLong()).isEqualTo(version);
    }

    @Test
    void aDonorThatIsNotKnownYetIsAskedToWaitAndNothingIsStored() throws Exception {
        Donor donor = unknownDonor();

        assertThat(call(get(SETTINGS), donor.token()).getHeader("Retry-After")).isNotBlank();
        problem(409, "donor-not-ready", get(SETTINGS), donor.token());
        problem(409, "donor-not-ready", change("PUSH", "\"0\""), donor.token());
        assertThat(jdbc.sql("SELECT count(*) FROM contact WHERE donor_id = ?").param(donor.id()).query(Long.class)
                .single()).isZero();

        donors.change(donor.id(), r -> r.withEligibility(donor.user(), true, 0));
        assertThat(json(200, get(SETTINGS), donor.token()).path("email").asString()).isEqualTo(donor.email());
    }

    @Test
    void theChannelIsChangedWithTheVersionThatWasRead() throws Exception {
        Donor donor = donor();
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");

        MockHttpServletResponse changed = call(change("PUSH", etag), donor.token());

        assertThat(changed.getStatus()).isEqualTo(200);
        assertThat(changed.getHeader("ETag")).isNotEqualTo(etag);
        JsonNode settings = codec.mapper().readTree(changed.getContentAsString());
        assertThat(settings.path("channel").asString()).isEqualTo("PUSH");
        assertThat(settings.path("effectiveChannel").asString()).isEqualTo("EMAIL");
        JsonNode stale = problem(412, "stale-settings", change("EMAIL", etag), donor.token());
        assertThat(stale.path("title").asString()).isEqualTo("Tus preferencias cambiaron");
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "0", "W/\"0\"", "\"0\", \"1\"", "\"x\"", "\"99\""})
    void anythingThatIsNotTheCurrentVersionIsStale(String etag) throws Exception {
        Donor donor = donor();
        json(200, get(SETTINGS), donor.token());

        problem(412, "stale-settings", change("PUSH", etag), donor.token());
    }

    @Test
    void theVersionIsRequired() throws Exception {
        problem(428, "if-match-required", body(put(SETTINGS), "{\"channel\":\"PUSH\"}"), donor().token());
    }

    @Test
    void telegramNeedsALinkedChat() throws Exception {
        Donor donor = donor();
        String etag = call(get(SETTINGS), donor.token()).getHeader("ETag");

        assertThat(problem(409, "telegram-not-linked", change("TELEGRAM", etag), donor.token()).path("detail").asString())
                .isEqualTo("Vincula primero tu cuenta de Telegram.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"channel\":null}", "{\"channel\":\"SMS\"}", "{\"channel\":3}"})
    void aBadChannelIsNamed(String json) throws Exception {
        assertThat(problem(400, "invalid-request", body(put(SETTINGS), json).header("If-Match", "\"0\""), donor().token())
                .at("/fields/0").asString()).isEqualTo("channel");
    }

    @Test
    void aBodyThatIsNotJsonIsRefused() throws Exception {
        problem(400, "invalid-request", body(put(SETTINGS), "{").header("If-Match", "\"0\""), donor().token());
    }

    @ParameterizedTest
    @ValueSource(strings = {"recruitment", "logistics", "hospital", "administrator", "auditor", "agent"})
    void onlyADonorHasSettings(String role) throws Exception {
        assertThat(call(get(SETTINGS), as(role)).getStatus()).isEqualTo(403);
        assertThat(call(change("EMAIL", "\"0\""), as(role)).getStatus()).isEqualTo(403);
        assertThat(call(get(SETTINGS), null).getStatus()).isEqualTo(401);
    }

    @Test
    void whoDeletesTheAccountLeavesNoContact() throws Exception {
        Donor donor = donor();
        json(200, get(SETTINGS), donor.token());

        donors.change(donor.id(), r -> r.erase());

        assertThat(jdbc.sql("SELECT count(*) FROM contact WHERE donor_id = ?").param(donor.id()).query(Long.class)
                .single()).isZero();
        // The token is valid for some minutes more: it must not bring the address back.
        problem(409, "donor-not-ready", get(SETTINGS), donor.token());
        assertThat(jdbc.sql("SELECT count(*) FROM contact WHERE donor_id = ?").param(donor.id()).query(Long.class)
                .single()).isZero();
    }

    private static MockHttpServletRequestBuilder change(String channel, String etag) {
        return body(put(SETTINGS), "{\"channel\":\"" + channel + "\"}").header("If-Match", etag);
    }
}
