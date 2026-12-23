package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.UserId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** HU-04 scenario 2: the donor asks staff to correct a confirmed blood type. */
class Hu04CorrectionRequestIT extends AbstractDonorsIT {

    @Autowired DonorRepository donors;

    private final UUID sub = UUID.randomUUID();
    private final UUID staff = UUID.randomUUID();
    private UUID donor;

    @BeforeEach
    void register() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk());
        donor = donors.findByUserId(new UserId(sub)).orElseThrow().id().value();
    }

    @Test
    void hu04_sc2_theDonorAsksForACorrectionAndStaffSeeItUntilTheyConfirm() throws Exception {
        confirm("A+");

        request().andExpect(status().isAccepted());
        request().andExpect(status().isAccepted()); // asking again keeps one request

        mvc.perform(get("/api/v1/donors/blood-type-corrections").with(recruitmentToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.donorId == '%s')]".formatted(donor)).value(hasSize(1)));

        // The review may end with the same value: the request is answered all the same.
        confirm("A+");

        mvc.perform(get("/api/v1/donors/blood-type-corrections").with(recruitmentToken()))
                .andExpect(jsonPath("$[?(@.donorId == '%s')]".formatted(donor)).isEmpty());
        assertThat(count("blood_type_correction", "resolved_by = ?", staff)).isEqualTo(1);
    }

    @Test
    void anUnconfirmedBloodTypeHasNothingToCorrect() throws Exception {
        request().andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/blood-type-not-confirmed"));
        assertThat(count("blood_type_correction", "donor_id = ?", donor)).isZero();
    }

    @Test
    void theDonorCannotListTheRequests() throws Exception {
        mvc.perform(get("/api/v1/donors/blood-type-corrections").with(donorToken(sub)))
                .andExpect(status().isForbidden());
    }

    private ResultActions request() throws Exception {
        return mvc.perform(post("/api/v1/donors/me/blood-type-correction").with(donorToken(sub)));
    }

    private void confirm(String type) throws Exception {
        mvc.perform(put("/api/v1/donors/{id}/blood-type", donor).with(recruitmentToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"" + type + "\"}"))
                .andExpect(status().isNoContent());
    }

    private RequestPostProcessor recruitmentToken() {
        return jwt().jwt(j -> j.subject(staff.toString())).authorities(new SimpleGrantedAuthority("ROLE_recruitment"));
    }
}
