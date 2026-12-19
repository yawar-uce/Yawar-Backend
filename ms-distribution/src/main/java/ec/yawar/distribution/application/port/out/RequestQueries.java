package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.RequestStatus;
import ec.yawar.distribution.domain.StatusChange;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Reads of requests, without locks. Every method runs in the transaction of the caller. */
public interface RequestQueries {

    /**
     * @param hospital only this one (the newest first); null for all, ordered by priority and age
     * @param statuses empty for all
     * @param priority null for all
     */
    record Filter(HospitalCode hospital, Set<RequestStatus> statuses, Priority priority) {
    }

    record RequestPage(List<DistributionRequest> items, int page, int size, long total) {
    }

    record HistoryPage(List<StatusChange> items, int page, int size, long total) {
    }

    Optional<DistributionRequest> find(UUID id);

    RequestPage list(Filter filter, int page, int size);

    /** Oldest change first. */
    HistoryPage history(UUID requestId, int page, int size);
}
