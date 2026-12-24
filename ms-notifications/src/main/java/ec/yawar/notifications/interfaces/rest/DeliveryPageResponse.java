package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.delivery.DeliveryLog.Row;
import ec.yawar.notifications.application.delivery.DeliveryStatus;
import ec.yawar.notifications.domain.message.Kind;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of the delivery log. */
@Schema(name = "DeliveryPage")
record DeliveryPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Item> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Deliveries that match the filters", requiredMode = RequiredMode.REQUIRED)
        long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    /** A channel a message really goes out by: PUSH is only a preference. */
    enum DeliveryChannel { EMAIL, TELEGRAM }

    @Schema(name = "Delivery", description = "One attempt series to deliver a message through one channel")
    record Item(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID notificationId,
            @Schema(types = {"string", "null"}, format = "uuid", description = "Null after the account was deleted")
            UUID donorId,
            @Schema(requiredMode = RequiredMode.REQUIRED) Kind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED) DeliveryChannel channel,
            @Schema(requiredMode = RequiredMode.REQUIRED) DeliveryStatus status,
            @Schema(requiredMode = RequiredMode.REQUIRED) int attempts,
            @Schema(types = {"string", "null"}) String errorCode,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant nextAttemptAt,
            @Schema(types = {"string", "null"}, format = "date-time") Instant sentAt) {

        static Item from(Row r) {
            return new Item(r.id(), r.notificationId(), r.donorId(), r.kind(),
                    DeliveryChannel.valueOf(r.channel().name()), r.status(), r.attempts(), r.errorCode(),
                    r.createdAt(), r.nextAttemptAt(), r.sentAt());
        }
    }

    static DeliveryPageResponse from(Page<Row> page) {
        return new DeliveryPageResponse(page.items().stream().map(Item::from).toList(), page.page(), page.size(),
                page.totalItems(), page.totalPages());
    }
}
