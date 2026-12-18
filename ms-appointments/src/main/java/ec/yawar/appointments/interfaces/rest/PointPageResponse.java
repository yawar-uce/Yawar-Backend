package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.PointPage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(name = "PointPageResponse", description = "One page of open donation points, ordered by name",
        requiredProperties = {"items", "page", "size", "hasNext"})
record PointPageResponse(List<PointResponse> items, int page, int size,
        @Schema(description = "True when a next page exists") boolean hasNext) {

    static PointPageResponse from(PointPage page) {
        return new PointPageResponse(page.items().stream().map(PointResponse::from).toList(), page.page(),
                page.size(), page.hasNext());
    }
}
