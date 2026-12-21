package ec.yawar.distribution.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.distribution.domain.SagaCommand.Type;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The normal road of a request, what people may do with it in each status, and its history. */
class DistributionRequestTest {

    static final Instant NOW = Instant.parse("2026-12-18T15:00:00Z");
    static final Instant LATER = NOW.plus(Duration.ofMinutes(1));
    static final Instant UNTIL = NOW.plus(Duration.ofMinutes(30));
    static final String NURSE = "user-of-the-hospital";
    static final String DRIVER = "user-of-logistics";
    static final UUID RESERVATION = UUID.randomUUID();
    static final List<ReservedUnit> UNITS = List.of(
            new ReservedUnit(UUID.randomUUID(), UUID.randomUUID(), NOW.plus(Duration.ofDays(5))));

    /** A request brought to a status by the normal road; nothing left to pull. */
    static DistributionRequest in(RequestStatus status) {
        DistributionRequest request = DistributionRequest.create(UUID.randomUUID(), new HospitalCode("quito-hcam"),
                new UnitsOrder(BloodType.O_NEG, Component.RBC, 1, Priority.URGENT), NURSE, NOW);
        if (status == RequestStatus.CANCELLED) {
            request.cancel(NURSE, NOW);
        } else if (status != RequestStatus.PENDING) {
            request.askReservation(RESERVATION, NOW);
            if (status == RequestStatus.REJECTED) {
                request.stockRejected(RESERVATION, NOW);
            } else {
                request.unitsReserved(RESERVATION, UNITS, UNTIL, NOW);
                if (status != RequestStatus.RESERVED) {
                    request.askDispatch(DRIVER, NOW);
                    request.dispatchConfirmed(RESERVATION, NOW);
                }
                if (status == RequestStatus.DELIVERED) {
                    request.askDelivery(DRIVER, NOW);
                    request.unitsDelivered(RESERVATION, NOW);
                }
            }
        }
        request.pullChanges();
        request.pullCommands();
        return request;
    }

    static DistributionRequest reserving() {
        DistributionRequest request = in(RequestStatus.PENDING);
        request.askReservation(RESERVATION, NOW);
        request.pullCommands();
        return request;
    }

    @Test
    void aNewRequestIsPendingAndItsHistoryStartsWithWhoCreatedIt() {
        DistributionRequest request = DistributionRequest.create(UUID.randomUUID(), new HospitalCode("quito-hcam"),
                new UnitsOrder(BloodType.O_NEG, Component.RBC, 2, Priority.EMERGENCY), NURSE, NOW);

        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        assertThat(request.pendingStep()).isNull();
        assertThat(request.attempts()).isZero();
        assertThat(request.pullChanges())
                .containsExactly(new StatusChange(null, RequestStatus.PENDING, null, NURSE, NOW));
        assertThat(request.pullCommands()).as("the dispatcher asks for the units, in its turn").isEmpty();
    }

    @Test
    void askingForTheReservationSendsReserveAndStaysPending() {
        DistributionRequest request = in(RequestStatus.PENDING);

        request.askReservation(RESERVATION, LATER);

        assertThat(request.status()).isEqualTo(RequestStatus.PENDING);
        assertThat(request.pendingStep()).isEqualTo(SagaStep.RESERVE);
        assertThat(request.attempts()).isEqualTo(1);
        assertThat(request.reservationId()).isEqualTo(RESERVATION);
        assertThat(request.pullCommands()).containsExactly(new SagaCommand(Type.RESERVE, RESERVATION));
        assertThat(request.pullCommands()).as("a command is handed over once").isEmpty();
        assertThatThrownBy(() -> request.askReservation(UUID.randomUUID(), LATER))
                .isInstanceOf(StepInProgressException.class);
    }

    @Test
    void theNormalRoadGoesFromPendingToDelivered() {
        DistributionRequest request = in(RequestStatus.PENDING);
        request.askReservation(RESERVATION, NOW);

        assertThat(request.unitsReserved(RESERVATION, UNITS, UNTIL, NOW)).isTrue();
        assertThat(request.status()).isEqualTo(RequestStatus.RESERVED);
        assertThat(request.pendingStep()).isNull();
        assertThat(request.units()).isEqualTo(UNITS);
        assertThat(request.reservedUntil()).isEqualTo(UNTIL);

        request.askDispatch(DRIVER, NOW);
        assertThat(request.status()).as("until ms-inventory confirms").isEqualTo(RequestStatus.RESERVED);
        assertThat(request.pendingStep()).isEqualTo(SagaStep.DISPATCH);
        assertThat(request.dispatchConfirmed(RESERVATION, NOW)).isTrue();
        assertThat(request.status()).isEqualTo(RequestStatus.DISPATCHED);
        assertThat(request.reservedUntil()).isNull();

        request.askDelivery(DRIVER, LATER);
        assertThat(request.pendingStep()).isEqualTo(SagaStep.DELIVER);
        assertThat(request.unitsDelivered(RESERVATION, LATER)).isTrue();
        assertThat(request.status()).isEqualTo(RequestStatus.DELIVERED);
        assertThat(request.pendingStep()).isNull();
        assertThat(request.units()).isEqualTo(UNITS);
        assertThat(request.updatedAt()).isEqualTo(LATER);

        assertThat(request.pullCommands()).extracting(SagaCommand::type)
                .containsExactly(Type.RESERVE, Type.DISPATCH, Type.DELIVER);
        assertThat(request.pullChanges()).extracting(StatusChange::to)
                .containsExactly(RequestStatus.RESERVED, RequestStatus.DISPATCHED, RequestStatus.DELIVERED);
    }

    @Test
    void theHistoryNamesWhoAskedForTheDispatchAndTheDelivery() {
        DistributionRequest request = in(RequestStatus.RESERVED);

        request.askDispatch(DRIVER, NOW);
        request.dispatchConfirmed(RESERVATION, LATER);

        assertThat(request.pullChanges()).containsExactly(
                new StatusChange(RequestStatus.RESERVED, RequestStatus.DISPATCHED, null, DRIVER, LATER));
    }

    @Test
    void withoutStockTheRequestIsRejectedWithItsReason() {
        DistributionRequest request = reserving();

        assertThat(request.stockRejected(RESERVATION, LATER)).isTrue();

        assertThat(request.status()).isEqualTo(RequestStatus.REJECTED);
        assertThat(request.statusReason()).isEqualTo(StatusReason.INSUFFICIENT_STOCK);
        assertThat(request.pullChanges()).containsExactly(new StatusChange(RequestStatus.PENDING,
                RequestStatus.REJECTED, StatusReason.INSUFFICIENT_STOCK, StatusChange.SYSTEM, LATER));
        assertThat(request.pullCommands()).isEmpty();
    }

    @Test
    void cancellingBeforeItsTurnSendsNothing() {
        DistributionRequest request = in(RequestStatus.PENDING);

        request.cancel(NURSE, LATER);

        assertThat(request.status()).isEqualTo(RequestStatus.CANCELLED);
        assertThat(request.pullCommands()).as("no reservation was ever asked for").isEmpty();
        assertThat(request.pullChanges()).containsExactly(new StatusChange(RequestStatus.PENDING,
                RequestStatus.CANCELLED, StatusReason.CANCELLED_BY_HOSPITAL, NURSE, LATER));
    }

    @Test
    void cancellingWhileReservingOrReservedReleasesTheUnits() {
        for (DistributionRequest request : List.of(reserving(), in(RequestStatus.RESERVED))) {
            request.cancel(NURSE, LATER);

            assertThat(request.status()).isEqualTo(RequestStatus.CANCELLED);
            assertThat(request.pendingStep()).isNull();
            assertThat(request.units()).isEmpty();
            assertThat(request.reservedUntil()).isNull();
            assertThat(request.pullCommands()).containsExactly(new SagaCommand(Type.RELEASE, RESERVATION));
        }
    }

    @Test
    void aDispatchThatIsBeingConfirmedCanBeNeitherCancelledNorRepeated() {
        DistributionRequest request = in(RequestStatus.RESERVED);
        request.askDispatch(DRIVER, NOW);

        assertThatThrownBy(() -> request.cancel(NURSE, NOW)).isInstanceOfSatisfying(StepInProgressException.class,
                e -> assertThat(e.step()).isEqualTo(SagaStep.DISPATCH));
        assertThatThrownBy(() -> request.askDispatch(DRIVER, NOW)).isInstanceOf(StepInProgressException.class);
    }

    @ParameterizedTest
    @EnumSource(value = RequestStatus.class, names = "FAILED", mode = EnumSource.Mode.EXCLUDE)
    void peopleCanOnlyDoWhatTheStatusAllows(RequestStatus status) {
        assertAllowed(status, RequestStatus.CANCELLED, Set.of(RequestStatus.PENDING, RequestStatus.RESERVED),
                () -> in(status).cancel(NURSE, NOW));
        assertAllowed(status, RequestStatus.DISPATCHED, Set.of(RequestStatus.RESERVED),
                () -> in(status).askDispatch(DRIVER, NOW));
        assertAllowed(status, RequestStatus.DELIVERED, Set.of(RequestStatus.DISPATCHED),
                () -> in(status).askDelivery(DRIVER, NOW));
    }

    private static void assertAllowed(RequestStatus from, RequestStatus to, Set<RequestStatus> allowed, Runnable step) {
        if (allowed.contains(from)) {
            step.run();
            return;
        }
        assertThatThrownBy(step::run).isInstanceOfSatisfying(InvalidRequestTransitionException.class, e -> {
            assertThat(e.from()).isEqualTo(from);
            assertThat(e.to()).isEqualTo(to);
        });
    }

    @ParameterizedTest
    @EnumSource(value = RequestStatus.class, names = "FAILED", mode = EnumSource.Mode.EXCLUDE)
    void anAnswerAboutAnotherReservationChangesNothing(RequestStatus status) {
        DistributionRequest request = in(status);
        UUID other = UUID.randomUUID();

        assertThat(request.unitsReserved(other, UNITS, UNTIL, LATER)).isFalse();
        assertThat(request.stockRejected(other, LATER)).isFalse();
        assertThat(request.dispatchConfirmed(other, LATER)).isFalse();
        assertThat(request.unitsDelivered(other, LATER)).isFalse();

        assertThat(request.status()).isEqualTo(status);
        assertThat(request.updatedAt()).isEqualTo(NOW);
        assertThat(request.pullChanges()).isEmpty();
    }

    @Test
    void aLateReservationOfACancelledRequestChangesNothing() {
        DistributionRequest request = reserving();
        request.cancel(NURSE, NOW);
        request.pullChanges();

        assertThat(request.unitsReserved(RESERVATION, UNITS, UNTIL, LATER)).isFalse();
        assertThat(request.stockRejected(RESERVATION, LATER)).isFalse();

        assertThat(request.status()).isEqualTo(RequestStatus.CANCELLED);
        assertThat(request.units()).isEmpty();
    }

    @Test
    void theStateMachineHasOnlyTheDocumentedTransitions() {
        assertThat(RequestStatus.PENDING.next()).isEqualTo(EnumSet.of(RequestStatus.PENDING, RequestStatus.RESERVED,
                RequestStatus.REJECTED, RequestStatus.CANCELLED, RequestStatus.FAILED));
        assertThat(RequestStatus.RESERVED.next()).isEqualTo(EnumSet.of(RequestStatus.PENDING,
                RequestStatus.DISPATCHED, RequestStatus.REJECTED, RequestStatus.CANCELLED, RequestStatus.FAILED));
        assertThat(RequestStatus.DISPATCHED.next()).isEqualTo(EnumSet.of(RequestStatus.PENDING,
                RequestStatus.DELIVERED, RequestStatus.FAILED));
        for (RequestStatus closed : List.of(RequestStatus.CANCELLED, RequestStatus.REJECTED)) {
            // Only when the release is refused: the units had already left, or staff must look at it.
            assertThat(closed.next()).isEqualTo(EnumSet.of(RequestStatus.DISPATCHED, RequestStatus.FAILED));
        }
        assertThat(RequestStatus.DELIVERED.next()).isEmpty();
        assertThat(RequestStatus.FAILED.next()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 51})
    void anOrderIsForOneToFiftyUnits(int quantity) {
        assertThatThrownBy(() -> new UnitsOrder(BloodType.O_NEG, Component.RBC, quantity, Priority.ROUTINE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"quito-hcam", "guayaquil-htmc", "hospital1", "a"})
    void aHospitalCodeIsKeptExactlyAsItCame(String code) {
        assertThat(new HospitalCode(code).value()).isEqualTo(code);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "Quito-HCAM", "quito hcam", "quito--hcam", "-quito", "quito-", "quito_hcam",
            "quito-hcam ", "ñ", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void aHospitalCodeIsLowercaseWordsWithHyphens(String code) {
        assertThatThrownBy(() -> new HospitalCode(code)).isInstanceOf(IllegalArgumentException.class);
    }
}
