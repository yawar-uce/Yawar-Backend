package ec.yawar.appointments.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The eligibility contract of {@link EligibilitySpecification}, every combination of flag, date and slot day. */
class EligibilitySpecificationTest {

    private static final LocalDate TODAY = LocalDate.of(2090, 3, 4);

    private final EligibilitySpecification spec = new EligibilitySpecification();

    private static Eligibility row(boolean eligible, LocalDate next, long version) {
        return new Eligibility(new DonorId(UUID.randomUUID()), "kc-sub-1", eligible, next, true, version);
    }

    /** eligible, nextEligibleDate, slot day, expected: accepted? and the date carried by a rejection. */
    static Stream<Arguments> combinations() {
        LocalDate past = TODAY.minusDays(3);
        LocalDate future = TODAY.plusDays(30);
        return Stream.of(
                // eligible = true: always accepted, whatever the date says
                Arguments.of(true, null, TODAY, true, null),
                Arguments.of(true, null, TODAY.plusDays(90), true, null),
                Arguments.of(true, past, TODAY, true, null),
                Arguments.of(true, TODAY, TODAY, true, null),
                Arguments.of(true, future, TODAY, true, null),
                Arguments.of(true, future, future.plusDays(1), true, null),
                // eligible = false, no date: rejected without a date
                Arguments.of(false, null, TODAY, false, null),
                Arguments.of(false, null, TODAY.plusDays(90), false, null),
                // eligible = false, date in the past or today: deferred for another reason, rejected without a date
                Arguments.of(false, past, TODAY, false, null),
                Arguments.of(false, past, TODAY.plusDays(90), false, null),
                Arguments.of(false, TODAY, TODAY, false, null),
                Arguments.of(false, TODAY, TODAY.plusDays(1), false, null),
                // eligible = false, date in the future: only slots from that date on, otherwise rejected with it
                Arguments.of(false, future, TODAY, false, future),
                Arguments.of(false, future, future.minusDays(1), false, future),
                Arguments.of(false, future, future, true, null),
                Arguments.of(false, future, future.plusDays(1), true, null),
                Arguments.of(false, TODAY.plusDays(1), TODAY.plusDays(1), true, null),
                Arguments.of(false, TODAY.plusDays(1), TODAY, false, TODAY.plusDays(1)));
    }

    @ParameterizedTest(name = "eligible={0} next={1} on={2} -> accepted={3}, rejected date={4}")
    @MethodSource("combinations")
    void everyCombinationFollowsTheContract(boolean eligible, LocalDate next, LocalDate on, boolean accepted,
            LocalDate carriedDate) {
        Eligibility row = row(eligible, next, 2);

        assertThat(spec.isSatisfiedBy(row, on, TODAY)).isEqualTo(accepted);
        if (accepted) {
            assertThat(spec.rejection(row, on, TODAY)).isEmpty();
            spec.requireSatisfiedBy(row, on, TODAY);
        } else {
            assertThat(spec.rejection(row, on, TODAY)).hasValueSatisfying(r -> assertThat(r.nextEligibleDate())
                    .isEqualTo(carriedDate));
            assertThatThrownBy(() -> spec.requireSatisfiedBy(row, on, TODAY)).isInstanceOf(NotEligibleException.class)
                    .satisfies(e -> {
                        NotEligibleException ex = (NotEligibleException) e;
                        assertThat(ex.code()).isEqualTo("not-eligible");
                        assertThat(ex.nextEligibleDate()).isEqualTo(carriedDate);
                    });
        }
    }

    // Sc3: not eligible yet -> the donor learns the date from which they can book.
    @Test
    void tooSoonSinceLastDonationRejectsWithTheNextEligibleDate() {
        Eligibility tooSoon = row(false, TODAY.plusDays(30), 2);

        assertThat(spec.rejection(tooSoon, TODAY, TODAY)).hasValueSatisfying(r -> assertThat(r.nextEligibleDate())
                .isEqualTo(TODAY.plusDays(30)));
    }

    @Test
    void aDatePassingDoesNotLiftADeferral() {
        Eligibility deferred = row(false, TODAY.plusDays(2), 2);

        assertThat(spec.isSatisfiedBy(deferred, TODAY.plusDays(2), TODAY)).isTrue();
        // Two days later the stored row is the same, but the date is no longer in the future: rejected for good.
        assertThat(spec.isSatisfiedBy(deferred, TODAY.plusDays(40), TODAY.plusDays(2))).isFalse();
        assertThat(spec.rejection(deferred, TODAY.plusDays(40), TODAY.plusDays(2)))
                .hasValueSatisfying(r -> assertThat(r.nextEligibleDate()).isNull());
    }

    @Test
    void anOlderOrEqualVersionDoesNotReplaceTheStoredRow() {
        Eligibility stored = row(true, null, 5);

        assertThat(row(false, null, 4).replaces(stored)).isFalse();
        assertThat(row(false, null, 5).replaces(stored)).isFalse();
        assertThat(row(false, null, 6).replaces(stored)).isTrue();
        assertThat(row(false, null, 0).replaces(null)).isTrue();
    }

    @Test
    void theRowNeedsANonBlankUserOrNoneAndANonNegativeVersion() {
        DonorId id = new DonorId(UUID.randomUUID());

        assertThatThrownBy(() -> new Eligibility(id, " ", true, null, true, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Eligibility(id, "sub", true, null, true, -1))
                .isInstanceOf(IllegalArgumentException.class);
        // A stored row whose subject moved to another donor has none.
        assertThat(new Eligibility(id, null, true, null, true, 0).userId()).isNull();
    }

    @Test
    void domainExceptionsExposeStableCodes() {
        assertThat(new DonorNotReadyException().code()).isEqualTo("donor-not-ready");
        assertThat(new AlreadyBookedException(new DonorId(UUID.randomUUID())).code()).isEqualTo("already-booked");
        assertThat(new SlotInPastException(new SlotId(UUID.randomUUID())).code()).isEqualTo("slot-in-the-past");
        assertThat(new IdempotencyKeyReusedException().code()).isEqualTo("idempotency-key-reused");
    }
}
