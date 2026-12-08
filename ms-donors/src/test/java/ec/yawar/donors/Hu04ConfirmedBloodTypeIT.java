package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** HU-04 scenario 2: a confirmed blood type is read-only for the donor; only recruitment changes it (RF-10). */
class Hu04ConfirmedBloodTypeIT extends AbstractDonorsIT {

    @Autowired DonorRepository donors;
    @Autowired ProfileAudit audit;
    @Autowired PlatformTransactionManager transactions;

    private final UUID sub = UUID.randomUUID();
    private final UUID staff = UUID.randomUUID();
    private DonorId donor;

    @BeforeEach
    void declareABloodType() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk());
        save("\"0\"", "{\"bloodType\":\"A+\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.bloodTypeConfirmed").value(false));
        donor = donors.findByUserId(new UserId(sub)).orElseThrow().id();
    }

    @Test
    void hu04_sc2_aConfirmedBloodTypeIsReadOnlyForTheDonor() throws Exception {
        confirm(donor, "O-").andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(jsonPath("$.bloodType").value("O-"))
                .andExpect(jsonPath("$.bloodTypeConfirmed").value(true));

        save("\"2\"", "{\"bloodType\":\"A+\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/blood-type-confirmed"));

        // The rest of the profile stays editable; leaving the blood type out or repeating it keeps it.
        save("\"2\"", "{\"phone\":\"0990000000\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.bloodType").value("O-"))
                .andExpect(jsonPath("$.bloodTypeConfirmed").value(true));
        save("\"3\"", "{\"bloodType\":\"O-\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.bloodTypeConfirmed").value(true));
    }

    @Test
    void aStaffCorrectionIsAuditedWithThePreviousValueAndRepeatingItIsNot() throws Exception {
        confirm(donor, "A+").andExpect(status().isNoContent());
        confirm(donor, "A+").andExpect(status().isNoContent());
        confirm(donor, "B+").andExpect(status().isNoContent());

        assertThat(audit.findByDonor(donor).stream().filter(e -> e.actor().value().equals(staff)))
                .extracting(e -> e.change().field(), e -> e.change().previousValue())
                .containsExactly(tuple("bloodTypeConfirmed", "false"), tuple("bloodType", "A+"));
    }

    @Test
    void theDonorCannotConfirmItAndAnUnknownDonorIsNotFound() throws Exception {
        mvc.perform(put("/api/v1/donors/{id}/blood-type", donor.value()).with(donorToken(sub))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"O-\"}"))
                .andExpect(status().isForbidden());
        confirm(DonorId.newId(), "O-").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No existe un donante con ese id."));
        confirm(donor, "C+").andExpect(status().isBadRequest());
        assertThat(donors.findById(donor).orElseThrow().bloodTypeConfirmed()).isFalse();
    }

    @Test
    void aConfirmationThatLosesAgainstAnotherWriteIsAConflictAndSavesNothing() throws Exception {
        long audited = audit.findByDonor(donor).size();
        CompletableFuture<ResultActions> response = new CompletableFuture<>();

        // Another write holds the row; the confirmation reads the old version, waits for it and then loses.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            jdbc.sql("UPDATE donor SET version = version + 1 WHERE id = ?").param(donor.value()).update();
            Thread.ofVirtual().start(() -> {
                try {
                    response.complete(confirm(donor, "O-"));
                } catch (Exception e) {
                    response.completeExceptionally(e);
                }
            });
            awaitABlockedWrite();
        });

        response.get(10, TimeUnit.SECONDS).andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/blood-type-conflict"))
                .andExpect(jsonPath("$.detail")
                        .value("El perfil del donante cambió al mismo tiempo. Repite la confirmación."));

        assertThat(audit.findByDonor(donor)).hasSize((int) audited);
        assertThat(donors.findById(donor).orElseThrow().bloodTypeConfirmed()).isFalse();
    }

    private void awaitABlockedWrite() {
        Instant deadline = Instant.now().plusSeconds(10);
        while (jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Long.class).single() == 0) {
            assertThat(Instant.now()).as("the confirmation never reached the locked row").isBefore(deadline);
            Thread.onSpinWait();
        }
    }

    private RequestPostProcessor recruitmentToken() {
        return jwt().jwt(j -> j.subject(staff.toString())).authorities(new SimpleGrantedAuthority("ROLE_recruitment"));
    }

    private ResultActions confirm(DonorId id, String type) throws Exception {
        return mvc.perform(put("/api/v1/donors/{id}/blood-type", id.value()).with(recruitmentToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"bloodType\":\"" + type + "\"}"));
    }

    private ResultActions save(String ifMatch, String body) throws Exception {
        return mvc.perform(put("/api/v1/donors/me").with(donorToken(sub)).header(HttpHeaders.IF_MATCH, ifMatch)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
