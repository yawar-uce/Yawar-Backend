package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.CurrentActor;
import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.IdempotencyKeyReusedException;
import ec.yawar.distribution.domain.UnitsOrder;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What people do with requests. Each method is one local transaction; there is no network call inside. */
@Service
public class RequestService {

    private final RequestRepository requests;
    private final RequestWriter writer;
    private final CurrentActor actor;
    private final Clock clock;

    public RequestService(RequestRepository requests, RequestWriter writer, CurrentActor actor, Clock clock) {
        this.requests = requests;
        this.writer = writer;
        this.actor = actor;
        this.clock = clock;
    }

    /**
     * Stores a PENDING request; {@link PriorityDispatcher} asks for its units when its turn comes. A repeat with the
     * same key returns the stored request as it is now, also when both arrive at once: the unique key of the table
     * decides.
     *
     * @throws IdempotencyKeyReusedException the key belongs to a request of this hospital with other data
     */
    @Transactional
    public DistributionRequest create(UnitsOrder order, HospitalCode hospital, String idempotencyKey) {
        DistributionRequest request = DistributionRequest.create(UUID.randomUUID(), hospital, order, actor.id(),
                clock.instant());
        if (requests.insert(request, idempotencyKey)) {
            return request;
        }
        DistributionRequest stored = requests.findByIdempotencyKey(hospital, idempotencyKey).orElseThrow();
        if (!stored.order().equals(order)) {
            throw new IdempotencyKeyReusedException();
        }
        return stored;
    }

    /**
     * The hospital gives up its request; units that were asked for are released.
     *
     * @throws RequestNotFoundException also when the request belongs to another hospital
     * @throws StaleRequestVersionException {@code expectedVersion} is not the current one
     */
    @Transactional
    public DistributionRequest cancel(UUID id, HospitalCode hospital, long expectedVersion) {
        return change(id, expectedVersion, request -> request.hospitalCode().equals(hospital),
                request -> request.cancel(actor.id(), clock.instant()));
    }

    /** Asks ms-inventory to send the reserved units; DISPATCHED when it confirms. */
    @Transactional
    public DistributionRequest dispatch(UUID id, long expectedVersion) {
        return change(id, expectedVersion, request -> true,
                request -> request.askDispatch(actor.id(), clock.instant()));
    }

    /** Tells ms-inventory that the hospital received the units; DELIVERED when it confirms. */
    @Transactional
    public DistributionRequest deliver(UUID id, long expectedVersion) {
        return change(id, expectedVersion, request -> true,
                request -> request.askDelivery(actor.id(), clock.instant()));
    }

    private DistributionRequest change(UUID id, long expectedVersion, Predicate<DistributionRequest> visible,
            Consumer<DistributionRequest> step) {
        DistributionRequest request = requests.findByIdForUpdate(id).filter(visible)
                .orElseThrow(RequestNotFoundException::new);
        if (request.version() != expectedVersion) {
            throw new StaleRequestVersionException();
        }
        step.accept(request);
        writer.save(request);
        return request;
    }
}
