package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.CallerHospital;
import ec.yawar.distribution.application.port.out.RequestQueries;
import ec.yawar.distribution.application.port.out.RequestQueries.Filter;
import ec.yawar.distribution.application.port.out.RequestQueries.HistoryPage;
import ec.yawar.distribution.application.port.out.RequestQueries.RequestPage;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.RequestStatus;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the caller may read: a hospital only its own requests, the staff all of them. Each read takes several
 * statements, so it uses one snapshot: a request never appears with the units of another moment.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class RequestQueryService {

    public static final int MAX_PAGE_SIZE = 50;

    private final RequestQueries queries;
    private final CallerHospital caller;

    public RequestQueryService(RequestQueries queries, CallerHospital caller) {
        this.queries = queries;
        this.caller = caller;
    }

    public RequestPage list(List<RequestStatus> statuses, Priority priority, int page, int size) {
        return queries.list(new Filter(caller.restriction().orElse(null),
                statuses == null ? Set.of() : Set.copyOf(statuses), priority), page, size);
    }

    /** @throws RequestNotFoundException also when it belongs to a hospital the caller may not see */
    public DistributionRequest one(UUID id) {
        Optional<HospitalCode> only = caller.restriction();
        return queries.find(id)
                .filter(request -> only.isEmpty() || only.get().equals(request.hospitalCode()))
                .orElseThrow(RequestNotFoundException::new);
    }

    /** @throws RequestNotFoundException also when it belongs to a hospital the caller may not see */
    public HistoryPage history(UUID id, int page, int size) {
        one(id);
        return queries.history(id, page, size);
    }
}
