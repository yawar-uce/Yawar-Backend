package ec.yawar.distribution.domain;

import ec.yawar.distribution.domain.SagaCommand.Type;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A blood request of a hospital and the state of its saga with ms-inventory. What people ask for (cancel, dispatch,
 * deliver) is refused with an exception when the status does not allow it; what ms-inventory answers is applied only
 * when it is about the current reservation and the step that is being waited for, and otherwise changes nothing (the
 * method returns {@code false}): answers can be repeated, late or out of order.
 *
 * <p>Every change leaves its history entry and the commands it needs in the aggregate; the use case stores the first
 * and hands the second to the outbox, all in one transaction.
 */
public final class DistributionRequest {

    /** A reservation with less time than this left should be dispatched first. */
    private static final Duration EXPIRING_SOON = Duration.ofMinutes(5);

    private final UUID id;
    private final HospitalCode hospitalCode;
    private final UnitsOrder order;
    private final Instant createdAt;
    private RequestStatus status;
    private StatusReason statusReason;
    private SagaStep pendingStep;
    private UUID stepMessageId;
    private String stepActor;
    private int attempts;
    private int expiriesInARow;
    private UUID reservationId;
    private Instant reservedUntil;
    private List<ReservedUnit> units;
    private Instant updatedAt;
    private long version;

    private final List<StatusChange> changes = new ArrayList<>();
    private final List<SagaCommand> commands = new ArrayList<>();

    /** Everything that is stored of a request; {@code stepMessageId} is the message of the pending
     * step and {@code stepActor} who asked for it. */
    public record Snapshot(UUID id, HospitalCode hospitalCode, UnitsOrder order, RequestStatus status,
            StatusReason statusReason, SagaStep pendingStep, UUID stepMessageId, String stepActor, int attempts,
            int expiriesInARow, UUID reservationId, Instant reservedUntil, List<ReservedUnit> units, Instant createdAt,
            Instant updatedAt, long version) {
    }

    private DistributionRequest(Snapshot s) {
        this.id = Objects.requireNonNull(s.id(), "id");
        this.hospitalCode = Objects.requireNonNull(s.hospitalCode(), "hospitalCode");
        this.order = Objects.requireNonNull(s.order(), "order");
        this.status = Objects.requireNonNull(s.status(), "status");
        this.createdAt = Objects.requireNonNull(s.createdAt(), "createdAt");
        this.statusReason = s.statusReason();
        this.pendingStep = s.pendingStep();
        this.stepMessageId = s.stepMessageId();
        this.stepActor = s.stepActor();
        this.attempts = s.attempts();
        this.expiriesInARow = s.expiriesInARow();
        this.reservationId = s.reservationId();
        this.reservedUntil = s.reservedUntil();
        this.units = List.copyOf(s.units());
        this.updatedAt = s.updatedAt();
        this.version = s.version();
    }

    public static DistributionRequest create(UUID id, HospitalCode hospital, UnitsOrder order, String actor,
            Instant now) {
        DistributionRequest request = new DistributionRequest(new Snapshot(id, hospital, order,
                RequestStatus.PENDING, null, null, null, null, 0, 0, null, null, List.of(), now, now, 0));
        request.changes.add(new StatusChange(null, RequestStatus.PENDING, null, actor, now));
        return request;
    }

    public static DistributionRequest restore(Snapshot stored) {
        return new DistributionRequest(stored);
    }

    public Snapshot snapshot() {
        return new Snapshot(id, hospitalCode, order, status, statusReason, pendingStep, stepMessageId, stepActor,
                attempts, expiriesInARow, reservationId, reservedUntil, units, createdAt, updatedAt, version);
    }

    // --- what the service and people ask for ------------------------------------------------------------------------

    /** The turn of a PENDING request came: ask ms-inventory for its units under a reservation id never used before. */
    public void askReservation(UUID newReservationId, Instant now) {
        requireStatus(RequestStatus.RESERVED, RequestStatus.PENDING);
        startStep(SagaStep.RESERVE, StatusChange.SYSTEM, now);
        attempts++;
        reservationId = Objects.requireNonNull(newReservationId, "newReservationId");
        commands.add(new SagaCommand(Type.RESERVE, reservationId));
    }

    /** Stays RESERVED until ms-inventory confirms that the units left. */
    public void askDispatch(String actor, Instant now) {
        requireStatus(RequestStatus.DISPATCHED, RequestStatus.RESERVED);
        startStep(SagaStep.DISPATCH, actor, now);
        expiriesInARow = 0;   // somebody attends it
        commands.add(new SagaCommand(Type.DISPATCH, reservationId));
    }

    /** Stays DISPATCHED until ms-inventory confirms the delivery. */
    public void askDelivery(String actor, Instant now) {
        requireStatus(RequestStatus.DELIVERED, RequestStatus.DISPATCHED);
        startStep(SagaStep.DELIVER, actor, now);
        commands.add(new SagaCommand(Type.DELIVER, reservationId));
    }

    /**
     * The hospital no longer wants the units. A reservation that was asked for is released even when its answer has not
     * arrived: ms-inventory refuses a reserve that comes after its release.
     */
    public void cancel(String actor, Instant now) {
        requireStatus(RequestStatus.CANCELLED, RequestStatus.PENDING, RequestStatus.RESERVED);
        if (pendingStep == SagaStep.DISPATCH) {
            throw new StepInProgressException(pendingStep);
        }
        if (status == RequestStatus.RESERVED || pendingStep == SagaStep.RESERVE) {
            commands.add(new SagaCommand(Type.RELEASE, reservationId));
        }
        dropUnits();
        become(RequestStatus.CANCELLED, StatusReason.CANCELLED_BY_HOSPITAL, actor, now);
    }

    // --- what ms-inventory answers ----------------------------------------------------------------------------------

    /** PENDING → RESERVED. */
    public boolean unitsReserved(UUID reservation, List<ReservedUnit> reserved, Instant until, Instant now) {
        if (!isWaitingFor(SagaStep.RESERVE, reservation)) {
            return false;
        }
        units = List.copyOf(reserved);
        reservedUntil = until;
        become(RequestStatus.RESERVED, null, StatusChange.SYSTEM, now);
        return true;
    }

    /** PENDING → REJECTED: there is not enough stock. */
    public boolean stockRejected(UUID reservation, Instant now) {
        if (!isWaitingFor(SagaStep.RESERVE, reservation)) {
            return false;
        }
        become(RequestStatus.REJECTED, StatusReason.INSUFFICIENT_STOCK, StatusChange.SYSTEM, now);
        return true;
    }

    /**
     * RESERVED → DISPATCHED. A request that was closed while its units were leaving (a dispatch without answer in time)
     * comes back as DISPATCHED: the units are on their way and somebody must receive them.
     */
    public boolean dispatchConfirmed(UUID reservation, Instant now) {
        if (!reservation.equals(reservationId)) {
            return false;
        }
        if (isClosed()) {
            become(RequestStatus.DISPATCHED, StatusReason.UNITS_ALREADY_LEFT, StatusChange.SYSTEM, now);
            return true;
        }
        if (status != RequestStatus.RESERVED) {
            return false;
        }
        reservedUntil = null;
        become(RequestStatus.DISPATCHED, null, stepActorOrSystem(), now);
        return true;
    }

    /** DISPATCHED → DELIVERED, also when the answer comes after its timeout. */
    public boolean unitsDelivered(UUID reservation, Instant now) {
        if (status != RequestStatus.DISPATCHED || !reservation.equals(reservationId)) {
            return false;
        }
        become(RequestStatus.DELIVERED, null, stepActorOrSystem(), now);
        return true;
    }

    /**
     * A reserved unit was blocked or discarded, or the reservation ran out: new units are needed. ms-inventory
     * announces one loss with up to two events; the second one finds no reservation to lose.
     *
     * @param release whether to send the release (it is harmless when ms-inventory already did it)
     * @param limits  how often the request may start again before it fails
     */
    public boolean unitsLost(UUID reservation, StatusReason reason, boolean release, RetryLimits limits, Instant now) {
        boolean held = status == RequestStatus.RESERVED && reservation.equals(reservationId);
        if (!held && !isWaitingFor(SagaStep.RESERVE, reservation)) {
            return false;
        }
        startAgain(reason, release, limits, now);
        return true;
    }

    /**
     * ms-inventory refused a command of this saga. The compensation of each code is the one of its README ("Rejection
     * codes"); a pair of command and code that the table does not have stops the saga, for the staff to see.
     */
    public boolean commandRefused(Type command, UUID reservation, RejectionCode code, RetryLimits limits, Instant now) {
        return switch (command) {
            case RESERVE -> isWaitingFor(SagaStep.RESERVE, reservation) && reserveRefused(code, limits, now);
            case DISPATCH -> isWaitingFor(SagaStep.DISPATCH, reservation) && dispatchRefused(code, limits, now);
            case DELIVER -> isWaitingFor(SagaStep.DELIVER, reservation) && deliverRefused(code, limits, now);
            case RELEASE -> reservation.equals(reservationId) && releaseRefused(code, now);
        };
    }

    /** Nothing is held, so nothing is released. */
    private boolean reserveRefused(RejectionCode code, RetryLimits limits, Instant now) {
        switch (code) {
            case RELEASED_BEFORE_RESERVED ->
                    become(RequestStatus.CANCELLED, code.reason(), StatusChange.SYSTEM, now);
            case UNIT_EXPIRED, INVALID_UNIT_TRANSITION -> startAgain(code.reason(), false, limits, now);
            default -> become(RequestStatus.FAILED, code.reason(), StatusChange.SYSTEM, now);
        }
        return true;
    }

    /**
     * The units are still held, except when the reservation does not exist. A reservation that is in another state and
     * whose time is over expired: this refusal came before the event that says so.
     */
    private boolean dispatchRefused(RejectionCode code, RetryLimits limits, Instant now) {
        boolean expired = code == RejectionCode.INVALID_RESERVATION_STATE && !now.isBefore(reservedUntil);
        startAgain(expired ? StatusReason.RESERVATION_EXPIRED : code.reason(),
                code != RejectionCode.RESERVATION_NOT_FOUND, limits, now);
        return true;
    }

    /**
     * Repeating does not help. The table says to send the dispatch first when the reservation is still CONFIRMED; that
     * cannot happen here, because a request is DISPATCHED only after ms-inventory said that its units left.
     */
    private boolean deliverRefused(RejectionCode code, RetryLimits limits, Instant now) {
        if (code == RejectionCode.RESERVATION_NOT_FOUND) {
            startAgain(code.reason(), false, limits, now);
        } else {
            become(RequestStatus.FAILED, code.reason(), StatusChange.SYSTEM, now);
        }
        return true;
    }

    private boolean releaseRefused(RejectionCode code, Instant now) {
        if (!isClosed() && !(status == RequestStatus.PENDING && pendingStep == null)) {
            return false;
        }
        if (code == RejectionCode.INVALID_RESERVATION_STATE && isClosed()) {
            become(RequestStatus.DISPATCHED, StatusReason.UNITS_ALREADY_LEFT, StatusChange.SYSTEM, now);
        } else {
            become(RequestStatus.FAILED, code.reason(), StatusChange.SYSTEM, now);
        }
        return true;
    }

    /**
     * ms-inventory did not answer the pending step in time. A reservation or a dispatch is given up: REJECTED and a
     * release. A delivery has nothing to release; logistics can confirm it again, and a late answer still counts.
     */
    public void timeOut(Instant now) {
        if (pendingStep == null) {
            return;
        }
        if (pendingStep == SagaStep.DELIVER) {
            pendingStep = null;
            stepMessageId = null;
            updatedAt = now;
            return;
        }
        commands.add(new SagaCommand(Type.RELEASE, reservationId));
        dropUnits();
        become(RequestStatus.REJECTED, StatusReason.SAGA_TIMEOUT, StatusChange.SYSTEM, now);
    }

    // --- rules ------------------------------------------------------------------------------------------------------

    private boolean isWaitingFor(SagaStep step, UUID reservation) {
        return pendingStep == step && reservation.equals(reservationId);
    }

    /** Over for the hospital, although a refused release can still bring news about its units. */
    private boolean isClosed() {
        return status == RequestStatus.CANCELLED || status == RequestStatus.REJECTED;
    }

    private String stepActorOrSystem() {
        return stepActor == null ? StatusChange.SYSTEM : stepActor;
    }

    /**
     * Back to wait for a turn, with a reservation id that is new each time; FAILED when the attempts ran out. A
     * reservation that expired is not a failure, so its attempt is given back; but after several in a row nobody attends
     * the request, and it must not hold units for ever: it is FAILED and released (harmless when ms-inventory already
     * did it).
     */
    private void startAgain(StatusReason reason, boolean release, RetryLimits limits, Instant now) {
        if (reason == StatusReason.RESERVATION_EXPIRED) {
            attempts--;
            expiriesInARow++;
        } else {
            expiriesInARow = 0;
        }
        boolean abandoned = expiriesInARow >= limits.maxExpiries();
        if (release || abandoned) {
            commands.add(new SagaCommand(Type.RELEASE, reservationId));
        }
        dropUnits();
        if (abandoned) {
            become(RequestStatus.FAILED, StatusReason.RESERVATION_ABANDONED, StatusChange.SYSTEM, now);
        } else {
            become(attempts < limits.maxAttempts() ? RequestStatus.PENDING : RequestStatus.FAILED, reason,
                    StatusChange.SYSTEM, now);
        }
    }

    private void requireStatus(RequestStatus target, RequestStatus... allowed) {
        if (!List.of(allowed).contains(status)) {
            throw new InvalidRequestTransitionException(status, target);
        }
    }

    private void startStep(SagaStep step, String actor, Instant now) {
        if (pendingStep != null) {
            throw new StepInProgressException(pendingStep);
        }
        pendingStep = step;
        stepActor = actor;
        updatedAt = now;
    }

    private void dropUnits() {
        units = List.of();
        reservedUntil = null;
    }

    /** The only place where the status changes: whatever was being waited for is over, and the history knows. */
    private void become(RequestStatus target, StatusReason reason, String actor, Instant now) {
        if (!status.canBecome(target)) {
            throw new InvalidRequestTransitionException(status, target);
        }
        changes.add(new StatusChange(status, target, reason, actor, now));
        status = target;
        statusReason = reason;
        pendingStep = null;
        stepMessageId = null;
        stepActor = null;
        updatedAt = now;
    }

    // --- for the use cases ------------------------------------------------------------------------------------------

    /** The history entries that {@link #pullChanges()} will hand over. */
    public List<StatusChange> changes() {
        return List.copyOf(changes);
    }

    /** The history entries since the last call, oldest first. */
    public List<StatusChange> pullChanges() {
        return pull(changes);
    }

    /** The commands to send since the last call, in order. */
    public List<SagaCommand> pullCommands() {
        return pull(commands);
    }

    /** The command was handed over as that message. The timeout of a step counts from when its message leaves. */
    public void sentAs(SagaCommand command, UUID messageId) {
        if (command.type() != Type.RELEASE) {
            stepMessageId = messageId;
        }
    }

    private static <T> List<T> pull(List<T> pending) {
        List<T> pulled = List.copyOf(pending);
        pending.clear();
        return pulled;
    }

    /** The repository stored it under this version. */
    public void storedAs(long storedVersion) {
        this.version = storedVersion;
    }

    public UUID id() {
        return id;
    }

    public HospitalCode hospitalCode() {
        return hospitalCode;
    }

    public UnitsOrder order() {
        return order;
    }

    public RequestStatus status() {
        return status;
    }

    public StatusReason statusReason() {
        return statusReason;
    }

    /** The step ms-inventory has not answered yet, or null. */
    public SagaStep pendingStep() {
        return pendingStep;
    }

    /** Reservations asked for, without the ones that expired. */
    public int attempts() {
        return attempts;
    }

    /** The reservation of the last attempt, or null before the first one. */
    public UUID reservationId() {
        return reservationId;
    }

    public Instant reservedUntil() {
        return reservedUntil;
    }

    /** RESERVED and with less than five minutes left, or none: its units go back to the stock unless they leave now. */
    public boolean reservationExpiringSoon(Instant now) {
        return status == RequestStatus.RESERVED && reservedUntil != null
                && now.isAfter(reservedUntil.minus(EXPIRING_SOON));
    }

    public List<ReservedUnit> units() {
        return units;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public long version() {
        return version;
    }
}
