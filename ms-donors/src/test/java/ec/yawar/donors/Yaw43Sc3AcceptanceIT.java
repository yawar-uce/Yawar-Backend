package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * YAW-43 scenario 3: the minimum interval between donations is configuration (RN-01), per sex, in months. Here a man
 * waits one month and a woman two, instead of the defaults of three and four; a donor whose sex is not known gets the
 * longer one.
 */
@TestPropertySource(properties = {
        "yawar.donors.eligibility.min-interval.male=P1M",
        "yawar.donors.eligibility.min-interval.female=P2M"})
class Yaw43Sc3AcceptanceIT extends AbstractDonationIT {

    @Test
    void yaw43_sc3_theIntervalComesFromTheConfigurationOfEachSex() throws Exception {
        LocalDate today = eligibility.today();
        Registered man = donor("MALE");
        Registered woman = donor("FEMALE");
        Registered unknown = donor(null);

        deliver(donation(man.id(), today));
        deliver(donation(woman.id(), today));
        deliver(donation(unknown.id(), today));

        assertThat(payloadOf(snapshots(man.id()).getLast(), "$.nextEligibleDate")).isEqualTo(today.plusMonths(1).toString());
        assertThat(payloadOf(snapshots(woman.id()).getLast(), "$.nextEligibleDate")).isEqualTo(today.plusMonths(2).toString());
        assertThat(payloadOf(snapshots(unknown.id()).getLast(), "$.nextEligibleDate")).isEqualTo(today.plusMonths(2).toString());
    }

    @Test
    void yaw43_sc3_aDonationThatTheShorterIntervalAlreadyCoversMakesNoOneWait() throws Exception {
        Registered man = donor("MALE");

        deliver(donation(man.id(), eligibility.today().minusMonths(1)));

        assertThat(stored(man.id())).containsEntry("eligible", true);
        assertThat(snapshotVersions(man.id())).containsExactly(0L, 1L);
    }
}
