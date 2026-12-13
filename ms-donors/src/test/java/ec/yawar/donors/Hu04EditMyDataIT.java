package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** HU-04: the donor edits their own data (RF-10). */
class Hu04EditMyDataIT extends AbstractDonorsIT {

    private final UUID sub = UUID.randomUUID();

    @Autowired DonorRepository donors;
    @Autowired ProfileAudit audit;

    @Test
    void hu04_sc1_changesToContactDataChannelAndPointAreSaved() throws Exception {
        UUID point = UUID.randomUUID();
        register();

        save("\"0\"", """
                {"phone":"+593990000000","telegramUsername":"@yawar_donor","preferredChannel":"TELEGRAM",
                 "preferredPointId":"%s"}""".formatted(point))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(jsonPath("$.phone").value("+593990000000"))
                .andExpect(jsonPath("$.telegramUsername").value("yawar_donor"))
                .andExpect(jsonPath("$.preferredChannel").value("TELEGRAM"))
                .andExpect(jsonPath("$.preferredPointId").value(point.toString()));

        save("\"1\"", """
                {"preferredChannel":"EMAIL"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.preferredChannel").value("EMAIL"))
                .andExpect(jsonPath("$.phone").isEmpty());
    }

    @Test
    void hu04_sc1_everyChangeIsAuditedWithWhoWhenAndThePreviousValue() throws Exception {
        register();
        save("\"0\"", "{\"phone\":\"0990000000\",\"bloodType\":\"AB+\"}").andExpect(status().isOk());
        save("\"1\"", "{\"phone\":\"0980000000\",\"bloodType\":\"AB+\"}").andExpect(status().isOk());
        save("\"2\"", "{\"phone\":\"0980000000\",\"bloodType\":\"AB+\"}").andExpect(status().isOk());

        DonorId donor = donors.findByUserId(new UserId(sub)).orElseThrow().id();
        assertThat(audit.findByDonor(donor))
                .extracting(e -> e.change().field(), e -> e.change().previousValue(), e -> e.actor().value())
                .containsExactly(tuple("bloodType", null, sub), tuple("phone", null, sub),
                        tuple("phone", "0990000000", sub));
        assertThat(audit.findByDonor(donor)).allSatisfy(e -> assertThat(e.at()).isNotNull());
        // At rest the previous value is not readable (RNF-02).
        byte[] stored = jdbc.sql("SELECT previous_value FROM profile_audit WHERE donor_id = ? AND previous_value IS NOT NULL")
                .param(donor.value()).query(byte[].class).single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("0990000000");
    }

    @Test
    void aStaleVersionChangesNothing() throws Exception {
        register();
        save("\"0\"", "{\"phone\":\"0990000000\"}").andExpect(status().isOk());

        save("\"0\"", "{\"phone\":\"0980000000\"}").andExpect(status().isPreconditionFailed());

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(jsonPath("$.phone").value("0990000000"));
        // The rejected change leaves no trace either.
        assertThat(count("profile_audit", "donor_id = ?", donors.findByUserId(new UserId(sub)).orElseThrow().id().value()))
                .isEqualTo(1);
    }

    @Test
    void withoutIfMatchTheAnswerIsAProblemWithItsCode() throws Exception {
        register();

        mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).contentType("application/json")
                        .content("{\"phone\":\"0990000000\"}"))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/if-match-required"))
                .andExpect(jsonPath("$.status").value(428));

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(jsonPath("$.phone").doesNotExist());
    }

    @Test
    void invalidContactDataIsRejectedNamingTheFieldsOnly() throws Exception {
        register();

        save("\"0\"", "{\"phone\":\"call me\",\"telegramUsername\":\"x\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("phone"))
                .andExpect(jsonPath("$.fields[1]").value("telegramUsername"));
        save("\"0\"", "{\"preferredChannel\":\"FAX\"}").andExpect(status().isBadRequest());
    }

    private void register() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk());
    }

    private ResultActions save(String ifMatch, String body) throws Exception {
        return mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).header(HttpHeaders.IF_MATCH, ifMatch)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
