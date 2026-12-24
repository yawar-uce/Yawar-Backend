package ec.yawar.notifications.interfaces.rest;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.inbox.Entry;
import ec.yawar.notifications.domain.message.Kind;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of the inbox. */
@Schema(name = "NotificationPage")
public record NotificationPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Item> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Messages that match the filter", requiredMode = RequiredMode.REQUIRED) long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    @Schema(name = "Notification", description = "One message of the inbox")
    public record Item(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) Kind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED) String title,
            @Schema(requiredMode = RequiredMode.REQUIRED) String body,
            @Schema(types = {"string", "null"}, description = "Path of the web app where to go on") String link,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(types = {"string", "null"}, format = "date-time", description = "Null when unread")
            Instant readAt) {

        public static Item from(Entry e) {
            return new Item(e.id(), e.message().kind(), e.message().title(), e.message().body(), e.message().link(),
                    e.createdAt(), e.readAt());
        }
    }

    static NotificationPageResponse from(Page<Entry> page) {
        return new NotificationPageResponse(page.items().stream().map(Item::from).toList(), page.page(), page.size(),
                page.totalItems(), page.totalPages());
    }
}
