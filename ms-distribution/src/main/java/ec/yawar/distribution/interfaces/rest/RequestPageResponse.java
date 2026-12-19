package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.application.port.out.RequestQueries.RequestPage;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;

/** One page of requests. */
@Schema(name = "RequestPage")
record RequestPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) List<RequestResponse> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Requests that match the filters", requiredMode = RequiredMode.REQUIRED) long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    static RequestPageResponse from(RequestPage page, Instant now) {
        return new RequestPageResponse(page.items().stream().map(item -> RequestResponse.from(item, now)).toList(),
                page.page(), page.size(), page.total(), Pages.count(page.total(), page.size()));
    }
}
