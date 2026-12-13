package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import ec.yawar.donors.application.EligibilityService;
import ec.yawar.donors.application.RecordDonationUseCase;
import ec.yawar.donors.domain.DonorId;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.ResultActions;

/**
 * HU-05, "download my data": the donor gets a file with what the service holds about them, and nothing about anyone
 * else, staff included.
 */
@ExtendWith(OutputCaptureExtension.class)
class Hu05DataExportIT extends AbstractDonorsIT {

    private static final String URL = "/api/v1/donors/me/export";

    @Autowired RecordDonationUseCase recordDonation;
    @Autowired EligibilityService eligibility;

    private final UUID sub = UUID.randomUUID();
    private final UUID staff = UUID.randomUUID();
    private String donor;

    @BeforeEach
    void register() throws Exception {
        donor = registerDonor(sub);
    }

    @Test
    void hu05_downloadsProfileConsentsChangesAndRequestsAsAFileThatIsNotCached() throws Exception {
        save(sub, "0", """
                {"birthDate":"1996-03-14","sex":"FEMALE","bloodType":"O+","phone":"0991234567"}""");
        save(sub, "1", """
                {"birthDate":"1996-03-14","sex":"FEMALE","bloodType":"O+","phone":"0987654321"}""");
        consent(sub, "COMMUNICATIONS", true);
        consent(sub, "COMMUNICATIONS", false);
        confirm(donor, "A-");
        requestCorrection(sub);

        export(token(sub, "ana@example.test", "Ana Prueba"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        org.hamcrest.Matchers.matchesPattern(
                                "attachment; filename=\"yawar-my-data-\\d{4}-\\d{2}-\\d{2}\\.json\"")))
                .andExpect(jsonPath("$.exportedAt").isNotEmpty())
                .andExpect(jsonPath("$.account.email").value("ana@example.test"))
                .andExpect(jsonPath("$.account.name").value("Ana Prueba"))
                .andExpect(jsonPath("$.profile.id").value(donor))
                .andExpect(jsonPath("$.profile.bloodType").value("A-"))
                .andExpect(jsonPath("$.profile.bloodTypeConfirmed").value(true))
                .andExpect(jsonPath("$.profile.birthDate").value("1996-03-14"))
                .andExpect(jsonPath("$.profile.phone").value("0987654321"))
                .andExpect(jsonPath("$.bloodTypeConfirmedAt").isNotEmpty())
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING", "COMMUNICATIONS")))
                .andExpect(jsonPath("$.consents[0].revokedAt").value(nullValue()))
                .andExpect(jsonPath("$.consents[1].revokedAt").isNotEmpty())
                .andExpect(jsonPath("$.profileChanges[?(@.field == 'phone' && @.previousValue == '0991234567')].changedBy")
                        .value(contains("SELF")))
                .andExpect(jsonPath("$.profileChanges[?(@.field == 'bloodType' && @.previousValue == 'O+')].changedBy")
                        .value(contains("STAFF")))
                .andExpect(jsonPath("$.bloodTypeCorrectionRequests", hasSize(1)))
                .andExpect(jsonPath("$.bloodTypeCorrectionRequests[0].requestedAt").isNotEmpty())
                .andExpect(jsonPath("$.bloodTypeCorrectionRequests[0].resolvedAt").value(nullValue()));
    }

    @Test
    void hu05_noStaffIdentifierIsExposed() throws Exception {
        save(sub, "0", """
                {"bloodType":"O+"}""");
        confirm(donor, "O+");
        requestCorrection(sub);
        confirm(donor, "B+");

        String body = export(token(sub, "ana@example.test", "Ana"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bloodTypeCorrectionRequests[0].resolvedAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        // The database does know who it was.
        assertThat(count("profile_audit", "actor_user_id = ?", staff)).isPositive();
        assertThat(count("blood_type_correction", "resolved_by = ?", staff)).isEqualTo(1);
        assertThat(body).doesNotContain(staff.toString(), "actor", "resolvedBy", sub.toString());
    }

    @Test
    void hu05_anotherDonorsDataNeverAppears() throws Exception {
        UUID otherSub = UUID.randomUUID();
        String other = registerDonor(otherSub);
        save(otherSub, "0", """
                {"birthDate":"1985-07-01","sex":"MALE","bloodType":"AB-","phone":"0977777777","telegramUsername":"otro_donante"}""");
        save(otherSub, "1", """
                {"birthDate":"1985-07-02","sex":"MALE","bloodType":"AB-","phone":"0966666666"}""");
        consent(otherSub, "COMMUNICATIONS", true);
        confirm(other, "AB-");
        requestCorrection(otherSub);

        String body = export(token(sub, "ana@example.test", "Ana"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profile.id").value(donor))
                .andExpect(jsonPath("$.profile.bloodType").value(nullValue()))
                .andExpect(jsonPath("$.bloodTypeConfirmedAt").value(nullValue()))
                .andExpect(jsonPath("$.consents[*].purpose").value(contains("DATA_PROCESSING")))
                .andExpect(jsonPath("$.profileChanges", hasSize(0)))
                .andExpect(jsonPath("$.bloodTypeCorrectionRequests", hasSize(0)))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(other, "AB-", "1985-07", "0977777777", "0966666666", "otro_donante");
    }

    @Test
    void hu05_anAccountWithoutANameOrEmailStillDownloads() throws Exception {
        export(donorToken(sub))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account.email").value(nullValue()))
                .andExpect(jsonPath("$.account.name").value(nullValue()));
    }

    @Test
    void hu05_downloadingChangesNothingAndWritesNoPersonalDataToTheLogs(CapturedOutput output) throws Exception {
        save(sub, "0", """
                {"phone":"0991234567"}""");
        long events = count("outbox", "aggregate_id = ?", donor);

        export(token(sub, "ana.privada@example.test", "Ana Privada")).andExpect(status().isOk());

        assertThat(count("outbox", "aggregate_id = ?", donor)).isEqualTo(events);
        assertThat(count("donor", "user_id = ? AND version = 1", sub)).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("ana.privada@example.test", "Ana Privada", "0991234567");
    }

    @Test
    void hu05_theFileCarriesTheLastDonationAndTheDateTheDonorMayDonateAgain() throws Exception {
        export(donorToken(sub)).andExpect(status().isOk())
                .andExpect(jsonPath("$.lastDonationDate").value(nullValue()))
                .andExpect(jsonPath("$.nextEligibleDate").value(nullValue()));
        save(sub, "0", """
                {"birthDate":"1996-03-14","sex":"MALE"}""");
        LocalDate donated = eligibility.today().minusDays(10);
        recordDonation.execute(new DonorId(UUID.fromString(donor)), UUID.randomUUID(), donated);

        export(donorToken(sub)).andExpect(status().isOk())
                .andExpect(jsonPath("$.lastDonationDate").value(donated.toString()))
                .andExpect(jsonPath("$.nextEligibleDate").value(donated.plusMonths(3).toString()));
    }

    @Test
    void theProfileSaysWhenTheDonorMayDonateAgainAndNullWhenItMayNow() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk())
                .andExpect(jsonPath("$.nextEligibleDate").value(nullValue()));
        save(sub, "0", """
                {"birthDate":"1996-03-14","sex":"MALE"}""");
        LocalDate donated = eligibility.today().minusDays(10);
        recordDonation.execute(new DonorId(UUID.fromString(donor)), UUID.randomUUID(), donated);

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk())
                .andExpect(jsonPath("$.nextEligibleDate").value(donated.plusMonths(3).toString()));
    }

    @Test
    void hu05_anAccountWithoutAProfileGetsNotFoundAndNoneIsCreated() throws Exception {
        UUID unknown = UUID.randomUUID();

        export(donorToken(unknown))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/profile-not-found"));

        assertThat(count("donor", "user_id = ?", unknown)).isZero();
    }

    @Test
    void hu05_withoutATokenItIsUnauthorized() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized()).andExpect(content().string(""));
    }

    @Test
    void hu05_withoutTheDonorRoleItIsForbidden() throws Exception {
        // Same account, other roles: the role alone decides.
        for (String role : List.of("ROLE_recruitment", "ROLE_administrator", "ROLE_auditor")) {
            export(jwt().jwt(j -> j.subject(sub.toString())).authorities(new SimpleGrantedAuthority(role)))
                    .andExpect(status().isForbidden()).andExpect(content().string(""));
        }
    }

    private static JwtRequestPostProcessor token(UUID subject, String email, String name) {
        return jwt().jwt(j -> j.subject(subject.toString()).claim("email", email).claim("name", name))
                .authorities(new SimpleGrantedAuthority("ROLE_donor"));
    }

    private ResultActions export(JwtRequestPostProcessor token) throws Exception {
        return mvc.perform(get(URL).with(token));
    }

    private String registerDonor(UUID subject) throws Exception {
        return JsonPath.read(mvc.perform(get("/api/v1/donors/me").with(donorToken(subject))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.id");
    }

    private void save(UUID subject, String version, String body) throws Exception {
        mvc.perform(put("/api/v1/donors/me").with(donorToken(subject))
                        .header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private void consent(UUID subject, String purpose, boolean granted) throws Exception {
        mvc.perform(post("/api/v1/donors/me/consents").with(donorToken(subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"%s\",\"granted\":%s}".formatted(purpose, granted)))
                .andExpect(status().isOk());
    }

    private void confirm(String donorId, String bloodType) throws Exception {
        mvc.perform(put("/api/v1/donors/{id}/blood-type", donorId)
                        .with(jwt().jwt(j -> j.subject(staff.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_recruitment")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bloodType\":\"%s\"}".formatted(bloodType)))
                .andExpect(status().isNoContent());
    }

    private void requestCorrection(UUID subject) throws Exception {
        mvc.perform(post("/api/v1/donors/me/blood-type-correction").with(donorToken(subject)))
                .andExpect(status().isAccepted());
    }
}
