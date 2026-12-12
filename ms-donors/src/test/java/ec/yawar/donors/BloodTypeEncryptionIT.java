package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.UserId;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** YAW-42, acceptance of RNF-02: the blood type is unreadable in the database and only its owner gets it. */
class BloodTypeEncryptionIT extends AbstractDonorsIT {

    @Autowired DonorRepository donors;

    @Test
    void theRawColumnIsNotReadableInTheDatabase() {
        UUID sub = donorWith(BloodType.AB_NEGATIVE);

        byte[] raw = jdbc.sql("SELECT blood_type FROM donor WHERE user_id = ?").param(sub).query(byte[].class).single();
        String keyId = jdbc.sql("SELECT blood_type_key_id FROM donor WHERE user_id = ?").param(sub)
                .query(String.class).single();

        assertThat(new String(raw, StandardCharsets.ISO_8859_1)).doesNotContain("AB-", "AB_NEGATIVE");
        assertThat(keyId).isEqualTo("v1");
        assertThat(donors.findByUserId(new UserId(sub)).orElseThrow().bloodType()).isEqualTo(BloodType.AB_NEGATIVE);
    }

    @Test
    void theOwnerGetsTheDecryptedValue() throws Exception {
        UUID sub = donorWith(BloodType.O_NEGATIVE);

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.bloodType").value("O-"));
    }

    @Test
    void anotherDonorAndOtherRolesNeverGetIt() throws Exception {
        UUID owner = donorWith(BloodType.O_NEGATIVE);

        // Another donor only ever reaches their own profile (T01).
        mvc.perform(get("/api/v1/donors/me").with(donorToken(UUID.randomUUID())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.bloodType").isEmpty());
        for (String role : new String[] {"ROLE_recruitment", "ROLE_hospital", "ROLE_administrator", "ROLE_auditor"}) {
            mvc.perform(get("/api/v1/donors/me").with(jwt().jwt(j -> j.subject(owner.toString()))
                            .authorities(new SimpleGrantedAuthority(role))))
                    .andExpect(status().isForbidden()).andExpect(content().string(""));
        }
    }

    @Test
    void theRegistrationEventCarriesNoHealthData() throws Exception {
        UUID sub = UUID.randomUUID();
        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub))).andExpect(status().isOk());

        // Every event of the donor, the eligibility snapshot included.
        String payload = jdbc.sql("SELECT string_agg(payload::text, ' ') FROM outbox WHERE aggregate_id = "
                + "(SELECT id::text FROM donor WHERE user_id = ?)").param(sub).query(String.class).single();

        assertThat(payload).doesNotContainIgnoringCase("blood");
    }

    private UUID donorWith(BloodType type) {
        UUID sub = UUID.randomUUID();
        donors.insertIfAbsent(Donor.register(new UserId(sub)).withBloodType(type));
        return sub;
    }
}
