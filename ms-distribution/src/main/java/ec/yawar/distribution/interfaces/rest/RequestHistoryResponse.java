package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.application.port.out.RequestQueries.HistoryPage;
import ec.yawar.distribution.domain.RequestStatus;
import ec.yawar.distribution.domain.StatusChange;
import ec.yawar.distribution.domain.StatusReason;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of the timeline of a request, oldest change first. */
@Schema(name = "RequestHistoryPage")
record RequestHistoryResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) UUID requestId,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Change> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Changes recorded for the request", requiredMode = RequiredMode.REQUIRED)
        long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    @Schema(name = "RequestStatusChange")
    record Change(
            @Schema(description = "Status the request left; null in the first entry", nullable = true)
            RequestStatus from,
            @Schema(requiredMode = RequiredMode.REQUIRED) RequestStatus to,
            @Schema(description = "Why; null for the normal steps", nullable = true) StatusReason reason,
            @Schema(description = "User id of the person who asked for the change, or `system`",
                    requiredMode = RequiredMode.REQUIRED) String actor,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant at) {

        static Change from(StatusChange change) {
            return new Change(change.from(), change.to(), change.reason(), change.actor(), change.at());
        }
    }

    static RequestHistoryResponse from(UUID requestId, HistoryPage page) {
        return new RequestHistoryResponse(requestId, page.items().stream().map(Change::from).toList(), page.page(),
                page.size(), page.total(), Pages.count(page.total(), page.size()));
    }
}
