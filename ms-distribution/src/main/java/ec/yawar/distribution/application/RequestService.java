package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.CurrentActor;
import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.IdempotencyKeyReusedException;
import ec.yawar.distribution.domain.UnitsOrder;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What people do with requests. Each method is one local transaction; there is no network call inside. */
@Service
public class RequestService {

    private final RequestRepository requests;
    private final CurrentActor actor;
    private final Clock clock;

    public RequestService(RequestRepository requests, CurrentActor actor, Clock clock) {
        this.requests = requests;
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
}
