package ec.yawar.distribution.infrastructure.messaging;

import ec.yawar.distribution.application.port.out.RequestEvents;
import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.ReservedUnit;
import ec.yawar.distribution.domain.StatusChange;
import ec.yawar.distribution.domain.StatusReason;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@link RequestEvents} on the transactional outbox of yawar-platform; the relay publishes them to {@code yawar.events}
 * after commit. The payload records below are the contract of {@code docs/asyncapi/ms-distribution.yaml}: additive
 * changes only. They name the hospital, which is an institution, and never the person who acted (LOPDP).
 */
@Component
class OutboxRequestEvents implements RequestEvents {

    static final String CREATED = "distribution.request.created";
    static final String RESERVED = "distribution.request.reserved";
    static final String DISPATCHED = "distribution.request.dispatched";
    static final String DELIVERED = "distribution.request.delivered";
    static final String REJECTED = "distribution.request.rejected";
    static final String CANCELLED = "distribution.request.cancelled";
    static final String FAILED = "distribution.request.failed";

    private static final String REQUEST = "request";

    private final Outbox outbox;

    OutboxRequestEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    /** Payload of {@value #CREATED}. */
    public record RequestCreated(UUID requestId, String hospitalCode, BloodType bloodType,
            ec.yawar.distribution.domain.Component component, int quantity, Priority priority) {
    }

    /** Payload of {@value #RESERVED}. */
    public record RequestReserved(UUID requestId, String hospitalCode, BloodType bloodType,
            ec.yawar.distribution.domain.Component component, int quantity, Priority priority, UUID reservationId,
            Instant reservedUntil, List<UUID> unitIds) {
    }

    /** Payload of {@value #DISPATCHED}; {@code reason} is null for a normal dispatch. */
    public record RequestDispatched(UUID requestId, String hospitalCode, BloodType bloodType,
            ec.yawar.distribution.domain.Component component, int quantity, Priority priority, UUID reservationId,
            List<UUID> unitIds, StatusReason reason) {
    }

    /** Payload of {@value #DELIVERED}. */
    public record RequestDelivered(UUID requestId, String hospitalCode, BloodType bloodType,
            ec.yawar.distribution.domain.Component component, int quantity, Priority priority, UUID reservationId,
            List<UUID> unitIds) {
    }

    /** Payload of {@value #REJECTED}, {@value #CANCELLED} and {@value #FAILED}; {@code reservationId} may be null. */
    public record RequestClosed(UUID requestId, String hospitalCode, BloodType bloodType,
            ec.yawar.distribution.domain.Component component, int quantity, Priority priority, UUID reservationId,
            StatusReason reason) {
    }

    /** Going back to PENDING for a new reservation is a matter of the saga, not news for the others. */
    @Override
    public void statusChanged(DistributionRequest r, StatusChange change) {
        switch (change.to()) {
            case PENDING -> {
                if (change.from() == null) {
                    append(CREATED, r, new RequestCreated(r.id(), r.hospitalCode().value(), r.order().bloodType(),
                            r.order().component(), r.order().quantity(), r.order().priority()));
                }
            }
            case RESERVED -> append(RESERVED, r, new RequestReserved(r.id(), r.hospitalCode().value(),
                    r.order().bloodType(), r.order().component(), r.order().quantity(), r.order().priority(),
                    r.reservationId(), r.reservedUntil(), unitIds(r)));
            case DISPATCHED -> append(DISPATCHED, r, new RequestDispatched(r.id(), r.hospitalCode().value(),
                    r.order().bloodType(), r.order().component(), r.order().quantity(), r.order().priority(),
                    r.reservationId(), unitIds(r), change.reason()));
            case DELIVERED -> append(DELIVERED, r, new RequestDelivered(r.id(), r.hospitalCode().value(),
                    r.order().bloodType(), r.order().component(), r.order().quantity(), r.order().priority(),
                    r.reservationId(), unitIds(r)));
            case REJECTED -> append(REJECTED, r, closed(r, change));
            case CANCELLED -> append(CANCELLED, r, closed(r, change));
            case FAILED -> append(FAILED, r, closed(r, change));
        }
    }

    private static RequestClosed closed(DistributionRequest r, StatusChange change) {
        return new RequestClosed(r.id(), r.hospitalCode().value(), r.order().bloodType(), r.order().component(),
                r.order().quantity(), r.order().priority(), r.reservationId(), change.reason());
    }

    private static List<UUID> unitIds(DistributionRequest request) {
        return request.units().stream().map(ReservedUnit::unitId).toList();
    }

    private void append(String type, DistributionRequest request, Object payload) {
        outbox.append(OutboxMessage.event(type, REQUEST, request.id().toString(), request.version(), payload));
    }
}
