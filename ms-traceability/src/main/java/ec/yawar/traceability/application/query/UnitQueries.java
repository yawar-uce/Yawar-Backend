package ec.yawar.traceability.application.query;

import ec.yawar.traceability.domain.chain.UnitChain;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Port to the searches of units. */
public interface UnitQueries {

    /** Filters combine with AND; a null one does not count. */
    record Filter(UUID unitId, UUID donationId, UUID requestId, UUID donorId) {
    }

    record UnitSummary(UUID unitId, UUID donationId, UUID donorId, String component, String bloodType,
            UnitChain.State state, String stateReason, String hospitalCode, UUID requestId,
            List<UnitChain.MissingLink> missingLinks, Instant lastEventAt) {
    }

    /** The unit with the latest event first, then by id. */
    Page<UnitSummary> search(Filter filter, int page, int size);
}
