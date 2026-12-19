package ec.yawar.distribution.domain;

import static ec.yawar.distribution.domain.DistributionRequestTest.LATER;
import static ec.yawar.distribution.domain.DistributionRequestTest.NOW;
import static ec.yawar.distribution.domain.DistributionRequestTest.RESERVATION;
import static ec.yawar.distribution.domain.DistributionRequestTest.UNITS;
import static ec.yawar.distribution.domain.DistributionRequestTest.UNTIL;
import static ec.yawar.distribution.domain.DistributionRequestTest.in;
import static ec.yawar.distribution.domain.DistributionRequestTest.reserving;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.distribution.domain.SagaCommand.Type;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The compensations of the saga: the table "Rejection codes" of {@code ms-inventory/README.md} code by code, units that
 * are lost while reserved, and the timeout.
 */
class SagaCompensationTest {

    private static final RetryLimits LIMITS = new RetryLimits(3, 4);
    private static final RetryLimits ONE_ATTEMPT = new RetryLimits(1, 4);

    private static DistributionRequest dispatching() {
        DistributionRequest request = in(RequestStatus.RESERVED);
        request.askDispatch("driver", NOW);
        request.pullCommands();
        return request;
    }

    private static DistributionRequest delivering() {
        DistributionRequest request = in(RequestStatus.DISPATCHED);
        request.askDelivery("driver", NOW);
        request.pullCommands();
        return request;
    }

    /** A request whose hospital cancelled it while it was RESERVED: its release is on the way. */
    private static DistributionRequest releasing() {
        DistributionRequest request = in(RequestStatus.RESERVED);
        request.cancel("nurse", NOW);
        request.pullCommands();
        request.pullChanges();
        return request;
    }

    private static DistributionRequest waitingFor(Type command) {
        return switch (command) {
            case RESERVE -> reserving();
            case DISPATCH -> dispatching();
            case DELIVER -> delivering();
            case RELEASE -> releasing();
        };
    }

    /** Every row of the table: the refused command, its code, the status after it, and whether a release is sent. */
    @ParameterizedTest(name = "{0} refused with {1} -> {2}, release {4}")
    @CsvSource({
            "RESERVE,  released-before-reserved,  CANCELLED,  RELEASED_BEFORE_RESERVED,  false",
            "RESERVE,  unit-expired,              PENDING,    UNIT_NOT_ELIGIBLE,         false",
            "RESERVE,  invalid-unit-transition,   PENDING,    UNIT_NOT_ELIGIBLE,         false",
            "DISPATCH, unit-expired,              PENDING,    UNIT_NOT_ELIGIBLE,         true",
            "DISPATCH, invalid-unit-transition,   PENDING,    UNIT_NOT_ELIGIBLE,         true",
            "DISPATCH, invalid-reservation-state, PENDING,    INVALID_RESERVATION_STATE, true",
            "DISPATCH, reservation-not-found,     PENDING,    RESERVATION_NOT_FOUND,     false",
            "DELIVER,  invalid-unit-transition,   FAILED,     UNIT_NOT_ELIGIBLE,         false",
            "DELIVER,  invalid-reservation-state, FAILED,     INVALID_RESERVATION_STATE, false",
            "DELIVER,  reservation-not-found,     PENDING,    RESERVATION_NOT_FOUND,     false",
            "RELEASE,  invalid-unit-transition,   FAILED,     UNIT_NOT_ELIGIBLE,         false",
            "RELEASE,  invalid-reservation-state, DISPATCHED, UNITS_ALREADY_LEFT,        false"})
    void everyRejectionCodeHasItsCompensation(Type command, String code, RequestStatus status, StatusReason reason,
            boolean releases) {
        DistributionRequest request = waitingFor(command);
        RequestStatus from = request.status();

        assertThat(request.commandRefused(command, RESERVATION, RejectionCode.of(code).orElseThrow(), LIMITS,
                LATER)).isTrue();

        assertThat(request.status()).isEqualTo(status);
        assertThat(request.statusReason()).isEqualTo(reason);
        assertThat(request.pendingStep()).isNull();
        assertThat(request.pullCommands()).isEqualTo(
                releases ? List.of(new SagaCommand(Type.RELEASE, RESERVATION)) : List.of());
        assertThat(request.pullChanges())
                .containsExactly(new StatusChange(from, status, reason, StatusChange.SYSTEM, LATER));
        if (status == RequestStatus.PENDING) {
            assertThat(request.units()).isEmpty();
            UUID fresh = UUID.randomUUID();
            request.askReservation(fresh, LATER);
            assertThat(request.reservationId()).as("a new attempt uses a new reservation id").isEqualTo(fresh);
            assertThat(request.attempts()).isEqualTo(2);
        }
    }

    @ParameterizedTest
    @CsvSource({"RESERVE, unit-expired", "DISPATCH, unit-expired", "DISPATCH, reservation-not-found"})
    void withoutAttemptsLeftTheRequestFailsForTheStaffToSee(Type command, String code) {
        DistributionRequest request = waitingFor(command);

        request.commandRefused(command, RESERVATION, RejectionCode.of(code).orElseThrow(), ONE_ATTEMPT, LATER);

        assertThat(request.status()).isEqualTo(RequestStatus.FAILED);
    }

    @ParameterizedTest
    @EnumSource(Type.class)
    void aRefusalAboutAnotherReservationChangesNothing(Type command) {
        DistributionRequest request = waitingFor(command);
        RequestStatus before = request.status();

        assertThat(request.commandRefused(command, UUID.randomUUID(), RejectionCode.INVALID_UNIT_TRANSITION,
                LIMITS, LATER)).isFalse();

        assertThat(request.status()).isEqualTo(before);
        assertThat(request.pullCommands()).isEmpty();
    }

    @Test
    void theTombstoneOfACancelledRequestIsTheExpectedAnswer() {
        DistributionRequest request = reserving();
        request.cancel("nurse", NOW);
        request.pullChanges();

        assertThat(request.commandRefused(Type.RESERVE, RESERVATION, RejectionCode.RELEASED_BEFORE_RESERVED,
                LIMITS, LATER)).isFalse();

        assertThat(request.status()).isEqualTo(RequestStatus.CANCELLED);
        assertThat(request.statusReason()).isEqualTo(StatusReason.CANCELLED_BY_HOSPITAL);
    }

    @Test
    void aCodeOutsideTheTableIsNotGuessed() {
        assertThat(RejectionCode.of("something-new")).isEmpty();
    }

    @Test
    void aBlockedUnitReleasesTheReservationAndWaitsForNewUnits() {
        DistributionRequest request = in(RequestStatus.RESERVED);

        assertThat(request.unitsLost(RESERVATION, StatusReason.UNIT_BLOCKED, true, LIMITS, LATER)).isTrue();

        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        assertThat(request.units()).isEmpty();
        assertThat(request.reservedUntil()).isNull();
        assertThat(request.pullCommands()).containsExactly(new SagaCommand(Type.RELEASE, RESERVATION));
        assertThat(request.pullChanges()).containsExactly(new StatusChange(RequestStatus.RESERVED,
                RequestStatus.PENDING, StatusReason.UNIT_BLOCKED, StatusChange.SYSTEM, LATER));
        // ms-inventory announces the same loss twice: the unit and its reservation.
        assertThat(request.unitsLost(RESERVATION, StatusReason.UNIT_BLOCKED, false, LIMITS, LATER)).isFalse();
    }

    @Test
    void theLossMayArriveBeforeTheReservationItself() {
        DistributionRequest request = reserving();

        assertThat(request.unitsLost(RESERVATION, StatusReason.UNIT_DISCARDED, true, LIMITS, LATER)).isTrue();
        assertThat(request.unitsReserved(RESERVATION, UNITS, UNTIL, LATER)).as("too late").isFalse();

        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        assertThat(request.units()).isEmpty();
    }

    @Test
    void anExpiredReservationNeedsNoReleaseAndUsesNoAttempt() {
        DistributionRequest request = in(RequestStatus.RESERVED);

        // Even with a single attempt allowed: nothing failed, nobody dispatched it in time.
        assertThat(request.unitsLost(RESERVATION, StatusReason.RESERVATION_EXPIRED, false, ONE_ATTEMPT, LATER)).isTrue();

        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        assertThat(request.statusReason()).isEqualTo(StatusReason.RESERVATION_EXPIRED);
        assertThat(request.attempts()).isZero();
        assertThat(request.pullCommands()).isEmpty();
        request.askReservation(UUID.randomUUID(), LATER);
        assertThat(request.attempts()).isEqualTo(1);
    }

    /** The request, RESERVED again under a new reservation, which is returned. */
    private static UUID reserveAgain(DistributionRequest request) {
        UUID reservation = UUID.randomUUID();
        request.askReservation(reservation, NOW);
        assertThat(request.unitsReserved(reservation, UNITS, UNTIL, NOW)).isTrue();
        request.pullCommands();
        return reservation;
    }

    @Test
    void aRequestThatNobodyAttendsIsGivenUpAndItsUnitsReleased() {
        DistributionRequest request = in(RequestStatus.RESERVED);
        RetryLimits limits = new RetryLimits(1, 2);
        request.unitsLost(RESERVATION, StatusReason.RESERVATION_EXPIRED, false, limits, LATER);
        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        UUID second = reserveAgain(request);

        assertThat(request.unitsLost(second, StatusReason.RESERVATION_EXPIRED, false, limits, LATER)).isTrue();

        assertThat(request.status()).isEqualTo(RequestStatus.FAILED);
        assertThat(request.statusReason()).hasToString("RESERVATION_ABANDONED");
        assertThat(request.units()).isEmpty();
        assertThat(request.pullCommands()).containsExactly(new SagaCommand(Type.RELEASE, second));
        assertThat(request.attempts()).as("an expiry is still no failed attempt").isZero();
    }

    @Test
    void onlyExpiriesInARowCount() {
        RetryLimits limits = new RetryLimits(3, 2);

        DistributionRequest blocked = in(RequestStatus.RESERVED);
        blocked.unitsLost(RESERVATION, StatusReason.RESERVATION_EXPIRED, false, limits, LATER);
        blocked.unitsLost(reserveAgain(blocked), StatusReason.UNIT_BLOCKED, true, limits, LATER);
        blocked.unitsLost(reserveAgain(blocked), StatusReason.RESERVATION_EXPIRED, false, limits, LATER);
        assertThat(blocked.status()).as("a failure in between").isEqualTo(RequestStatus.PENDING);
        blocked.unitsLost(reserveAgain(blocked), StatusReason.RESERVATION_EXPIRED, false, limits, LATER);
        assertThat(blocked.status()).isEqualTo(RequestStatus.FAILED);

        DistributionRequest attended = in(RequestStatus.RESERVED);
        attended.unitsLost(RESERVATION, StatusReason.RESERVATION_EXPIRED, false, limits, LATER);
        UUID second = reserveAgain(attended);
        attended.askDispatch("driver", NOW);
        attended.commandRefused(Type.DISPATCH, second, RejectionCode.INVALID_RESERVATION_STATE, limits, UNTIL);
        assertThat(attended.status()).as("logistics attended it, too late").isEqualTo(RequestStatus.PENDING);
    }

    @Test
    void aDispatchRefusedBecauseTheReservationHadExpiredUsesNoAttemptEither() {
        DistributionRequest request = dispatching();

        // The refusal of the dispatch arrived before inventory.reservation.released (EXPIRED).
        assertThat(request.commandRefused(Type.DISPATCH, RESERVATION, RejectionCode.INVALID_RESERVATION_STATE,
                ONE_ATTEMPT, UNTIL)).isTrue();

        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        assertThat(request.statusReason()).isEqualTo(StatusReason.RESERVATION_EXPIRED);
        assertThat(request.attempts()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = RequestStatus.class, names = {"DISPATCHED", "DELIVERED", "CANCELLED", "REJECTED"})
    void unitsThatAreNoLongerHeldCannotBeLost(RequestStatus status) {
        assertThat(in(status).unitsLost(RESERVATION, StatusReason.UNIT_BLOCKED, true, LIMITS, LATER)).isFalse();
    }

    @Test
    void aReservationOrDispatchWithoutAnswerIsRejectedAndReleased() {
        for (DistributionRequest request : List.of(reserving(), dispatching())) {
            request.timeOut(LATER);

            assertThat(request.status()).isEqualTo(RequestStatus.REJECTED);
            assertThat(request.statusReason()).isEqualTo(StatusReason.SAGA_TIMEOUT);
            assertThat(request.units()).isEmpty();
            assertThat(request.pullCommands()).containsExactly(new SagaCommand(Type.RELEASE, RESERVATION));
            assertThat(request.unitsReserved(RESERVATION, UNITS, UNTIL, LATER)).as("too late").isFalse();
        }
    }

    @Test
    void unitsThatLeftAfterTheTimeoutAreNotLostFromSight() {
        DistributionRequest request = dispatching();
        request.timeOut(NOW);
        request.pullCommands();

        assertThat(request.dispatchConfirmed(RESERVATION, LATER)).isTrue();

        assertThat(request.status()).isEqualTo(RequestStatus.DISPATCHED);
        assertThat(request.statusReason()).isEqualTo(StatusReason.UNITS_ALREADY_LEFT);
        request.askDelivery("driver", LATER);
        assertThat(request.pullCommands()).containsExactly(new SagaCommand(Type.DELIVER, RESERVATION));
    }

    @Test
    void aDeliveryWithoutAnswerCanBeConfirmedAgainAndItsLateAnswerCounts() {
        DistributionRequest request = delivering();

        request.timeOut(LATER);

        assertThat(request.status()).as("the units are with the hospital: nothing to release")
                .isEqualTo(RequestStatus.DISPATCHED);
        assertThat(request.pendingStep()).isNull();
        assertThat(request.pullCommands()).isEmpty();
        assertThat(request.pullChanges()).isEmpty();
        assertThat(request.unitsDelivered(RESERVATION, LATER)).isTrue();
        assertThat(request.pullChanges()).containsExactly(
                new StatusChange(RequestStatus.DISPATCHED, RequestStatus.DELIVERED, null, "driver", LATER));
    }
}
