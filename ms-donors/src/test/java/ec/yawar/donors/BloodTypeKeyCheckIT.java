package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.UserId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** YAW-245: the start-up line that a restore relies on. */
@ExtendWith(OutputCaptureExtension.class)
class BloodTypeKeyCheckIT extends AbstractDonorsIT {

    @Autowired DonorRepository donors;
    @Autowired ApplicationRunner bloodTypeKeyCheck;

    @Test
    void reportsWhetherTheStoredBloodTypesCanBeRead(CapturedOutput output) throws Exception {
        UUID sub = UUID.randomUUID();
        donors.insertIfAbsent(Donor.register(new UserId(sub)).withBloodType(BloodType.A_POSITIVE));

        bloodTypeKeyCheck.run(new DefaultApplicationArguments());
        assertThat(output).contains("stored values readable").doesNotContain("A_POSITIVE");

        // As after restoring a database encrypted with another key.
        UUID foreign = UUID.randomUUID();
        donors.insertIfAbsent(Donor.register(new UserId(foreign)).withBloodType(BloodType.A_POSITIVE));
        jdbc.sql("UPDATE donor SET blood_type = decode(repeat('00', 31), 'hex') WHERE user_id = ?")
                .param(foreign).update();
        try {
            bloodTypeKeyCheck.run(new DefaultApplicationArguments());
            assertThat(output).contains("blood type key check FAILED: 1 of ");
        } finally {
            jdbc.sql("DELETE FROM donor WHERE user_id = ?").param(foreign).update();
        }
    }
}
