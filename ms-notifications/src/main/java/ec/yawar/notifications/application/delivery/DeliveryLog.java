package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Kind;
import java.time.Instant;
import java.util.UUID;

/** Port to read how the messages ended. There is no address to read: none is stored with them. */
public interface DeliveryLog {

    /** @param donorId null after the account was deleted */
    record Row(UUID id, UUID notificationId, UUID donorId, Kind kind, Channel channel, DeliveryStatus status,
            int attempts, String errorCode, Instant createdAt, Instant nextAttemptAt, Instant sentAt) {
    }

    /** Every filter can be null. {@code from} is included and {@code before} is not. */
    record Filter(DeliveryStatus status, Channel channel, UUID donorId, Instant from, Instant before) {
    }

    /** The newest first. */
    Page<Row> page(Filter filter, int page, int size);
}
