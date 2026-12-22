package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.domain.DistributionRequest;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Gives up the steps that ms-inventory did not answer in time, so no request waits for ever (RNF-07). */
@Service
public class SagaTimeouts {

    private static final Logger log = LoggerFactory.getLogger(SagaTimeouts.class);

    private final RequestRepository requests;
    private final RequestWriter writer;
    private final DistributionSettings settings;
    private final Clock clock;

    public SagaTimeouts(RequestRepository requests, RequestWriter writer, DistributionSettings settings,
            Clock clock) {
        this.requests = requests;
        this.writer = writer;
        this.settings = settings;
        this.clock = clock;
    }

    /** One batch, one short transaction; returns how many steps were given up. */
    @Transactional
    public int giveUpOverdue() {
        List<DistributionRequest> overdue = requests.lockOverdue(settings.sagaTimeout(), settings.batchSize());
        for (DistributionRequest request : overdue) {
            log.warn("No answer to {} of the request {} in {}", request.pendingStep(), request.id(),
                    settings.sagaTimeout());
            request.timeOut(clock.instant());
            writer.save(request);
        }
        return overdue.size();
    }
}
