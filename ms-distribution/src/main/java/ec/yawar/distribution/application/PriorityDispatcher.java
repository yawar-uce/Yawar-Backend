package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.domain.DispatchPolicy;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.Priority;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides which waiting request asks ms-inventory for its units next ({@link DispatchPolicy}). The commands of
 * ms-inventory go through one FIFO queue, so the priority has to be applied here, before the outbox, and only a few
 * reservations may be in flight.
 */
@Service
public class PriorityDispatcher {

    private final RequestRepository requests;
    private final RequestWriter writer;
    private final DistributionSettings settings;
    private final DispatchPolicy policy;
    private final Clock clock;

    public PriorityDispatcher(RequestRepository requests, RequestWriter writer, DistributionSettings settings,
            Clock clock) {
        this.requests = requests;
        this.writer = writer;
        this.settings = settings;
        this.policy = new DispatchPolicy(settings.agingStep());
        this.clock = clock;
    }

    /**
     * Sends one reservation. One transaction each: the relay publishes the outbox by {@code created_at}, which is the
     * start of the transaction, so two reservations of one transaction would have no order.
     *
     * @return false when nobody waits or the limit of reservations in flight is reached
     */
    @Transactional
    public boolean dispatchNext() {
        if (requests.countReservationsInFlight() >= settings.maxInFlight()) {
            return false;
        }
        Instant now = clock.instant();
        Optional<DistributionRequest> next = policy.next(
                Stream.of(Priority.values()).map(requests::lockOldestWaiting).flatMap(Optional::stream).toList(), now);
        next.ifPresent(request -> {
            request.askReservation(UUID.randomUUID(), now);
            writer.save(request);
        });
        return next.isPresent();
    }
}
