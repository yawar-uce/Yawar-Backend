package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.RejectionCode;
import ec.yawar.distribution.domain.ReservedUnit;
import ec.yawar.distribution.domain.SagaCommand;
import ec.yawar.distribution.domain.StatusReason;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies what ms-inventory answers to the saga. The request is found by its current reservation and locked, so an
 * answer and a change made by a person wait for each other; the domain decides whether the answer still means anything.
 */
@Service
public class InventoryAnswers {

    private static final Logger log = LoggerFactory.getLogger(InventoryAnswers.class);

    private final RequestRepository requests;
    private final RequestWriter writer;
    private final DistributionSettings settings;
    private final Clock clock;

    public InventoryAnswers(RequestRepository requests, RequestWriter writer, DistributionSettings settings,
            Clock clock) {
        this.requests = requests;
        this.writer = writer;
        this.settings = settings;
        this.clock = clock;
    }

    @Transactional
    public void unitsReserved(UUID reservationId, List<ReservedUnit> units, Instant until) {
        apply(reservationId, (request, now) -> request.unitsReserved(reservationId, units, until, now));
    }

    @Transactional
    public void stockRejected(UUID reservationId) {
        apply(reservationId, (request, now) -> request.stockRejected(reservationId, now));
    }

    @Transactional
    public void dispatchConfirmed(UUID reservationId) {
        apply(reservationId, (request, now) -> request.dispatchConfirmed(reservationId, now));
    }

    @Transactional
    public void unitsDelivered(UUID reservationId) {
        apply(reservationId, (request, now) -> request.unitsDelivered(reservationId, now));
    }

    /** A unit of the reservation was blocked or discarded. */
    @Transactional
    public void unitLost(UUID reservationId, StatusReason reason) {
        apply(reservationId, (request, now) -> request.unitsLost(reservationId, reason, true,
                settings.maxAttempts(), now));
    }

    /** ms-inventory released the reservation by itself: there is nothing left to release. */
    @Transactional
    public void reservationReleased(UUID reservationId, StatusReason reason) {
        apply(reservationId, (request, now) -> request.unitsLost(reservationId, reason, false,
                settings.maxAttempts(), now));
    }

    @Transactional
    public void commandRefused(SagaCommand.Type command, UUID reservationId, RejectionCode code) {
        log.warn("ms-inventory refused {} of the reservation {}: {}", command.routingKey(), reservationId, code);
        apply(reservationId, (request, now) -> request.commandRefused(command, reservationId, code,
                settings.maxAttempts(), now));
    }

    private void apply(UUID reservationId, BiPredicate<DistributionRequest, Instant> answer) {
        Optional<DistributionRequest> found = requests.findByReservationForUpdate(reservationId);
        if (found.isPresent() && answer.test(found.get(), clock.instant())) {
            writer.save(found.get());
            log.info("Request {} is {} ({})", found.get().id(), found.get().status(), found.get().statusReason());
        } else {
            log.info("Answer about the reservation {} ignored: late, repeated or of another request", reservationId);
        }
    }
}
