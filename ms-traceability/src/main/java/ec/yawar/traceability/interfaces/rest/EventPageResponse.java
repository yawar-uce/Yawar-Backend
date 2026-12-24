package ec.yawar.traceability.interfaces.rest;

import com.fasterxml.jackson.annotation.JsonRawValue;
import ec.yawar.traceability.application.query.Page;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of rows of the ledger. */
@Schema(name = "EventPage")
record EventPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Item> items,
        @Schema(requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Events that match the filters", requiredMode = RequiredMode.REQUIRED) long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    @Schema(name = "LedgerEvent", description = "One row of the ledger")
    record Item(
            @Schema(requiredMode = RequiredMode.REQUIRED) long position,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID eventId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String eventType,
            @Schema(requiredMode = RequiredMode.REQUIRED) String aggregateId,
            @Schema(requiredMode = RequiredMode.REQUIRED) long aggregateVersion,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant occurredAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant recordedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) String producer,
            @Schema(requiredMode = RequiredMode.REQUIRED) String correlationId,
            // Already JSON: it goes out as it was hashed.
            @JsonRawValue @Schema(type = "object", requiredMode = RequiredMode.REQUIRED) String payload,
            @Schema(requiredMode = RequiredMode.REQUIRED) String previousHash,
            @Schema(requiredMode = RequiredMode.REQUIRED) String hash) {
    }

    static EventPageResponse from(Page<LedgerEntry> page) {
        return new EventPageResponse(page.items().stream().map(EventPageResponse::item).toList(), page.page(),
                page.size(), page.totalItems(), page.totalPages());
    }

    private static Item item(LedgerEntry row) {
        DomainEvent e = row.event();
        return new Item(row.position(), e.eventId(), e.eventType(), e.aggregateId(), e.aggregateVersion(),
                e.occurredAt(), row.recordedAt(), e.producer(), e.correlationId(), e.payload(), row.previousHash(),
                row.hash());
    }
}
