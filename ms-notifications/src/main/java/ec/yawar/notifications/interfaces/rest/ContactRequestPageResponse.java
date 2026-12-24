package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.request.ContactRequest;
import ec.yawar.notifications.application.request.ContactRequests.Reachability;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of the requests made to a donor. */
@Schema(name = "ContactRequestPage")
record ContactRequestPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) UUID donorId,
        @Schema(requiredMode = RequiredMode.REQUIRED) Reachability reachability,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Item> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Requests made to the donor", requiredMode = RequiredMode.REQUIRED) long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    @Schema(name = "ContactRequest", description = "A request to a donor to contact the blood bank. Never a reason")
    record Item(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID donorId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String requestedBy,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant requestedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) ContactRequest.Status status) {

        static Item from(ContactRequest r) {
            return new Item(r.id(), r.donorId(), r.requestedBy(), r.requestedAt(), r.status());
        }
    }

    static ContactRequestPageResponse from(UUID donorId, Reachability reachability, Page<ContactRequest> page) {
        return new ContactRequestPageResponse(donorId, reachability, page.items().stream().map(Item::from).toList(),
                page.page(), page.size(), page.totalItems(), page.totalPages());
    }
}
