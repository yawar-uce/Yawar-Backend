package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Message;
import java.time.Instant;
import java.util.UUID;

/**
 * A message that this replica is sending now.
 *
 * @param attempts  tries before this one
 * @param expiresAt it is of no use from then on; null when it always is
 */
public record Delivery(UUID id, String source, UUID notificationId, UUID donorId, Channel channel, int attempts,
        Instant expiresAt, Message message) {
}
