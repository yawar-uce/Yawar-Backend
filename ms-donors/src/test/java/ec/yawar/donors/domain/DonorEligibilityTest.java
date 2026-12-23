package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DonorEligibilityTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);

    @Test
    void anEligibleDonorHasNoDate() {
        assertThatThrownBy(() -> new DonorEligibility(true, TODAY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DonorEligibility.deferredUntil(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aDateThatIsTodayOrEarlierDefersNothing() {
        assertThat(DonorEligibility.of(TODAY, TODAY)).isEqualTo(DonorEligibility.ALWAYS_ELIGIBLE);
        assertThat(DonorEligibility.of(TODAY.minusDays(1), TODAY)).isEqualTo(DonorEligibility.ALWAYS_ELIGIBLE);
        assertThat(DonorEligibility.of(null, TODAY)).isEqualTo(DonorEligibility.ALWAYS_ELIGIBLE);
        assertThat(DonorEligibility.of(TODAY.plusDays(1), TODAY))
                .isEqualTo(DonorEligibility.deferredUntil(TODAY.plusDays(1)));
    }

    @Test
    void theDateIsPublishedOnlyWhileItIsInTheFuture() {
        assertThat(DonorEligibility.deferredUntil(TODAY.plusDays(1)).publishedDate(TODAY)).isEqualTo(TODAY.plusDays(1));
        // A date that has come is not enough: a new snapshot with eligible true lifts the deferral, not the calendar.
        assertThat(DonorEligibility.deferredUntil(TODAY).publishedDate(TODAY)).isNull();
        assertThat(DonorEligibility.deferredUntil(TODAY.minusDays(3)).publishedDate(TODAY)).isNull();
        assertThat(DonorEligibility.ALWAYS_ELIGIBLE.publishedDate(TODAY)).isNull();
        assertThat(DonorEligibility.NEVER.publishedDate(TODAY)).isNull();
    }

    @Test
    void theSnapshotKeepsTheDateOnlyForAFutureDeferral() {
        DonorId donor = DonorId.newId();
        UserId account = new UserId(UUID.randomUUID());

        EligibilityChanged deferred = EligibilityChanged.of(donor, account,
                DonorEligibility.deferredUntil(TODAY.plusMonths(3)), true, TODAY);
        EligibilityChanged anonymized = EligibilityChanged.of(donor, null, DonorEligibility.NEVER, false, TODAY);

        assertThat(deferred).isEqualTo(new EligibilityChanged(donor.value(), account.value(), false,
                TODAY.plusMonths(3), true));
        assertThat(anonymized).isEqualTo(new EligibilityChanged(donor.value(), null, false, null, false));
    }
}
