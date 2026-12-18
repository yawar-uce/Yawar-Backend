package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EligibilityChangedTest {

    @Test
    void toStringNeverPrintsTheKeycloakSubject() {
        UUID donorId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        var event = new EligibilityChanged(donorId, userId, false, LocalDate.of(2027, 1, 1), true);

        assertThat(event.toString())
                .contains(donorId.toString())
                .contains("2027-01-01")
                .doesNotContain(userId.toString())
                .doesNotContain("userId");
    }

    @Test
    void anAnonymizedSnapshotPrintsWithoutFailing() {
        var event = new EligibilityChanged(UUID.randomUUID(), null, false, null, false);

        assertThat(event.toString()).startsWith("EligibilityChanged[");
    }
}
