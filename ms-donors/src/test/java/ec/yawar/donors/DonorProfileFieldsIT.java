package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Contact;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.PreferredChannel;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** HU-03: what the owner reads about the complementary profile. */
class DonorProfileFieldsIT extends AbstractDonorsIT {

    @Autowired DonorRepository donors;

    /** Scenario 1: the incomplete profile is reported, so the app can show its notice without blocking. */
    @Test
    void hu03_sc1_anIncompleteProfileListsWhatIsMissing() throws Exception {
        mvc.perform(get("/api/v1/donors/me").with(donorToken(UUID.randomUUID())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileComplete").value(false))
                .andExpect(jsonPath("$.missingFields[0]").value("birthDate"))
                .andExpect(jsonPath("$.missingFields[1]").value("sex"))
                .andExpect(jsonPath("$.missingFields.length()").value(2))
                .andExpect(jsonPath("$.birthDate").isEmpty());
    }

    @Test
    void theStoredFieldsAreReturnedToTheOwner() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID point = UUID.randomUUID();
        var profile = new ProfileData(LocalDate.of(1990, 12, 31), Sex.FEMALE, new BigDecimal("58.25"), point,
                BloodType.B_NEGATIVE, new Contact("+593990000000", "yawar_donor", PreferredChannel.TELEGRAM));
        donors.insertIfAbsent(new Donor(DonorId.newId(), new UserId(sub), profile, 0));

        mvc.perform(get("/api/v1/donors/me").with(donorToken(sub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.birthDate").value("1990-12-31"))
                .andExpect(jsonPath("$.sex").value("FEMALE"))
                .andExpect(jsonPath("$.weightKg").value(58.25))
                .andExpect(jsonPath("$.preferredPointId").value(point.toString()))
                .andExpect(jsonPath("$.bloodType").value("B-"))
                .andExpect(jsonPath("$.phone").value("+593990000000"))
                .andExpect(jsonPath("$.telegramUsername").value("yawar_donor"))
                .andExpect(jsonPath("$.preferredChannel").value("TELEGRAM"))
                .andExpect(jsonPath("$.profileComplete").value(true))
                .andExpect(jsonPath("$.missingFields").isEmpty());
        assertThat(donors.findByUserId(new UserId(sub)).orElseThrow().profile()).isEqualTo(profile);
        assertThat(count("donor", "profile_complete AND user_id = ?", sub)).isEqualTo(1);
    }
}
