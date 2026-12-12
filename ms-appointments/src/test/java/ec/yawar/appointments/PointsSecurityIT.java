package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

/** Who may call the donation points API (RBAC of SecurityConfig, repeated behind the API Gateway). */
class PointsSecurityIT extends AbstractAppointmentsIT {

    @Test
    void withoutATokenEveryOperationAnswers401WithAnEmptyBodyAndAChallenge() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String body = json(edit(fixedBody("Cruz Roja Quito"), null));

        mvc.perform(get(POINTS)).andExpect(status().isUnauthorized()).andExpect(content().string(""))
                .andExpect(header().exists("WWW-Authenticate"));
        mvc.perform(get(POINTS + "/" + point.id())).andExpect(status().isUnauthorized());
        mvc.perform(post(POINTS).contentType(MediaType.APPLICATION_JSON).content(json(fixedBody("X"))))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        mvc.perform(put(POINTS + "/" + point.id()).header("If-Match", point.etag())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));

        assertThat(jdbc.sql("SELECT count(*) FROM donation_point").query(Long.class).single()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"donor", "hospital", "logistics", "auditor", "agent"})
    void aTokenWithoutRecruitmentOrAdministratorGets403OnCreateAndEditAndNothingIsSaved(String role) throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));

        mvc.perform(post(POINTS).with(role(role)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(fixedBody("Intruso"))))
                .andExpect(status().isForbidden()).andExpect(content().string(""));
        putPoint(point.id(), point.etag(), edit(fixedBody("Renombrado"), "CLOSED"), role(role))
                .andExpect(status().isForbidden()).andExpect(content().string(""));

        assertThat(jdbc.sql("SELECT name || '/' || status || '/' || version FROM donation_point")
                .query(String.class).list()).containsExactly("Cruz Roja Quito/ACTIVE/0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"donor", "hospital", "logistics", "auditor", "recruitment", "administrator"})
    void anySignedInRoleMayReadTheListAndAnOpenPoint(String role) throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));

        list(role(role)).andExpect(status().isOk());
        one(point.id(), role(role)).andExpect(status().isOk());
    }

    @Test
    void administratorMayCreateAndEditLikeRecruitment() throws Exception {
        var created = mvc.perform(post(POINTS).with(administrator()).contentType(MediaType.APPLICATION_JSON)
                        .content(json(fixedBody("Cruz Roja Quito"))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        UUID id = UUID.fromString(created.getHeader("Location").substring(POINTS.length() + 1));

        putPoint(id, created.getHeader("ETag"), edit(fixedBody("Cruz Roja Norte"), null), administrator())
                .andExpect(status().isOk());
    }
}
