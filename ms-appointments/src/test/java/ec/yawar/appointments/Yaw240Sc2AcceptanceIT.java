package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-240 scenario 2 (HU-03 scenario 3): given the donor profile is incomplete, when I record the donation, then the
 * system requires the mandatory fields first: nothing is recorded until the profile is complete.
 */
class Yaw240Sc2AcceptanceIT extends AbstractBookingAcceptanceIT {

    @Test
    void yaw240_sc2_anIncompleteProfileIsRefusedAndNothingIsWrittenUntilItIsComplete() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        jdbc.sql("UPDATE eligibility SET profile_complete = false WHERE user_id = ?").param(donor).update();
        UUID appointment = appointmentToday(point.id(), donor);
        List<String> before = snapshot();

        expectProblem(intake(appointment, key()), 422, "profile-incomplete");

        assertThat(donationRows()).isZero();
        assertThat(donationEvents(appointment)).isZero();
        assertThat(snapshot()).isEqualTo(before);
        assertThat(appointmentStatus(appointment)).isEqualTo("BOOKED");

        // ms-donors announces the completed profile (a newer version): the same intake now works.
        jdbc.sql("UPDATE eligibility SET profile_complete = true, aggregate_version = 2 WHERE user_id = ?")
                .param(donor).update();
        intake(appointment, key()).andExpect(status().isCreated());
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
    }
}
