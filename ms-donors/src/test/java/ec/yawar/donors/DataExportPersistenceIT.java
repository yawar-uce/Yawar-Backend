package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.donors.application.port.BloodTypeCorrections;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The reads that only the data export needs, against the real PostgreSQL. */
class DataExportPersistenceIT extends AbstractDonorsIT {

    @Autowired DonorRepository donors;
    @Autowired BloodTypeCorrections corrections;

    @Test
    void theConfirmationDateIsEmptyUntilStaffConfirm() {
        Donor donor = register();
        assertThat(donors.bloodTypeConfirmedAt(donor.id())).isEmpty();

        assertThat(donors.update(donor.confirmBloodType(BloodType.fromLabel("O+")), donor.version())).isTrue();

        assertThat(donors.bloodTypeConfirmedAt(donor.id())).isPresent();
    }

    @Test
    void theRequestsOfOneDonorComeOldestFirstWithoutThoseOfOthers() {
        Donor donor = register();
        Donor other = register();
        Instant first = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(3600);
        corrections.open(donor.id(), first);
        corrections.resolve(donor.id(), new UserId(UUID.randomUUID()), first.plusSeconds(60));
        corrections.open(donor.id(), first.plusSeconds(120));
        corrections.open(other.id(), first.plusSeconds(30));

        assertThat(corrections.findByDonor(donor.id())).containsExactly(
                new BloodTypeCorrections.Request(first, first.plusSeconds(60)),
                new BloodTypeCorrections.Request(first.plusSeconds(120), null));
    }

    private Donor register() {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));
        assertThat(donors.insertIfAbsent(donor)).isTrue();
        return donor;
    }
}
