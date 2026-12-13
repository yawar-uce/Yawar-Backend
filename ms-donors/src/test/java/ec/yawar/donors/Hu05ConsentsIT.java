package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.ResultActions;

/**
 * HU-05 scenario 2: the donor revokes the communications consent. What ms-donors owes the campaigns is that the consent
 * stops being active and that ConsentRevoked leaves through the outbox.
 */
class Hu05ConsentsIT extends AbstractDonorsIT {

    private final UUID sub = UUID.randomUUID();
    private String donor;

    @BeforeEach
    void register() throws Exception {
        donor = JsonPath.read(mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.id");
    }

    @Test
    void hu05_sc2_revokingTheCommunicationsConsentRemovesItAndAnnouncesIt() throws Exception {
        change("COMMUNICATIONS", true).andExpect(status().isOk());

        change("COMMUNICATIONS", false)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING")));

        // The cached profile with the consent is stale: it is served again (ADR-046).
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)).header(HttpHeaders.IF_NONE_MATCH, "\"1\""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING")));
        assertThat(revocationEvents()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT aggregate_version FROM outbox WHERE aggregate_id = ? AND event_type = ?")
                .params(donor, "donors.consent.revoked").query(Long.class).single()).isEqualTo(2);
        // The revoked consent stays as evidence (LOPDP).
        assertThat(count("consent", "donor_id = ? AND purpose = 'COMMUNICATIONS' AND revoked_at IS NOT NULL",
                UUID.fromString(donor))).isEqualTo(1);
    }

    @Test
    void hu05_sc2_repeatingTheRevocationChangesNothing() throws Exception {
        change("COMMUNICATIONS", true).andExpect(status().isOk());
        change("COMMUNICATIONS", false).andExpect(status().isOk());

        change("COMMUNICATIONS", false)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"2\""));

        assertThat(revocationEvents()).isEqualTo(1);
    }

    @Test
    void hu05_sc2_revokingAConsentNeverGrantedPublishesNothing() throws Exception {
        change("COMMUNICATIONS", false)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING")));

        assertThat(revocationEvents()).isZero();
    }

    @Test
    void communicationsAreOffUntilTheDonorOptsInAndOnlyTheFirstGrantIsPublished() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING")));

        change("COMMUNICATIONS", true)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
                .andExpect(jsonPath("$.consents[*].purpose")
                        .value(containsInAnyOrder("DATA_PROCESSING", "COMMUNICATIONS")));
        change("COMMUNICATIONS", true).andExpect(header().string(HttpHeaders.ETAG, "\"1\""));

        // What the sign-up wrote (DonorRegistered, first eligibility snapshot) plus one grant: the repeat adds none.
        assertThat(count("outbox", "aggregate_id = ?", donor)).isEqualTo(3);
        assertThat(count("outbox", "aggregate_id = ? AND event_type = 'donors.consent.granted' "
                + "AND aggregate_version = 1 AND payload->>'purpose' = 'COMMUNICATIONS' "
                + "AND payload->>'policyVersion' IS NOT NULL", donor)).isEqualTo(1);
        assertThat(count("outbox", "aggregate_id = ? AND event_type IN ('donors.donor.registered', "
                + "'donors.eligibility.changed')", donor)).isEqualTo(2);
        // The event and the stored consent (and so the export) carry the same instant.
        assertThat(jdbc.sql("SELECT count(*) FROM outbox o JOIN consent c ON c.donor_id::text = o.aggregate_id "
                        + "AND c.purpose = 'COMMUNICATIONS' WHERE o.aggregate_id = ? "
                        + "AND o.event_type = 'donors.consent.granted' "
                        + "AND (o.payload->>'grantedAt')::timestamptz = c.granted_at")
                .param(donor).query(Long.class).single()).isEqualTo(1);
        assertThat(count("consent", "donor_id = ?", UUID.fromString(donor))).isEqualTo(2);
    }

    @Test
    void hu05_sc2_grantingAgainAfterARevocationKeepsBothPeriods() throws Exception {
        change("COMMUNICATIONS", true).andExpect(status().isOk());
        change("COMMUNICATIONS", false).andExpect(status().isOk());
        change("COMMUNICATIONS", true).andExpect(status().isOk());

        change("COMMUNICATIONS", false)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"4\""));

        assertThat(jdbc.sql("SELECT aggregate_version FROM outbox WHERE aggregate_id = ? AND event_type = ?")
                .params(donor, "donors.consent.revoked").query(Long.class).list()).containsExactlyInAnyOrder(2L, 4L);
        // Revoke then grant: the grants and the revocations interleave with increasing versions, none repeated.
        assertThat(jdbc.sql("SELECT aggregate_version FROM outbox WHERE aggregate_id = ? AND event_type = ?")
                .params(donor, "donors.consent.granted").query(Long.class).list()).containsExactlyInAnyOrder(1L, 3L);
        assertThat(count("consent", "donor_id = ? AND purpose = 'COMMUNICATIONS'", UUID.fromString(donor)))
                .isEqualTo(2);
    }

    @Test
    void aConsentChangeMakesAnOlderProfileVersionStale() throws Exception {
        change("COMMUNICATIONS", true).andExpect(status().isOk());

        mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"birthDate\":\"1996-03-14\",\"sex\":\"FEMALE\"}"))
                .andExpect(status().isPreconditionFailed());
    }

    @Test
    void theDataProcessingConsentCannotBeRevoked() throws Exception {
        change("DATA_PROCESSING", false)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/consent-not-revocable"));

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING")));
        assertThat(revocationEvents()).isZero();
    }

    @Test
    void anIncompleteOrUnknownConsentIsRejected() throws Exception {
        send("{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("granted"))
                .andExpect(jsonPath("$.fields[1]").value("purpose"));
        send("{\"purpose\":\"COMMUNICATIONS\"}").andExpect(status().isBadRequest());
        send("{\"purpose\":\"MARKETING\",\"granted\":true}").andExpect(status().isBadRequest());

        assertThat(count("consent", "donor_id = ?", UUID.fromString(donor))).isEqualTo(1);
    }

    @Test
    void anAccountWithoutAProfileGetsNotFound() throws Exception {
        mvc.perform(post("/api/v1/donors/me/consents").with(donorToken(UUID.randomUUID()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"COMMUNICATIONS\",\"granted\":true}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void withoutATokenItIsUnauthorized() throws Exception {
        mvc.perform(post("/api/v1/donors/me/consents").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"COMMUNICATIONS\",\"granted\":true}"))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
    }

    @Test
    void withoutTheDonorRoleItIsForbidden() throws Exception {
        // Same account, other role: the role alone decides.
        mvc.perform(post("/api/v1/donors/me/consents")
                        .with(jwt().jwt(j -> j.subject(sub.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_recruitment")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"COMMUNICATIONS\",\"granted\":true}"))
                .andExpect(status().isForbidden()).andExpect(content().string(""));

        assertThat(count("consent", "donor_id = ?", UUID.fromString(donor))).isEqualTo(1);
    }

    private long revocationEvents() {
        return count("outbox", "event_type = 'donors.consent.revoked' AND aggregate_id = ?", donor);
    }

    private ResultActions change(String purpose, boolean granted) throws Exception {
        return send("{\"purpose\":\"%s\",\"granted\":%s}".formatted(purpose, granted));
    }

    private ResultActions send(String body) throws Exception {
        return mvc.perform(post("/api/v1/donors/me/consents").with(donorToken(sub))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
