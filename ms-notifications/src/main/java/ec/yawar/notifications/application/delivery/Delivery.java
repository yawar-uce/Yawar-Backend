package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Message;
import java.util.UUID;

/**
 * A message that this replica is sending now.
 *
 * @param attempts tries before this one
 */
public record Delivery(UUID id, String source, UUID notificationId, UUID donorId, Channel channel, int attempts,
        Message message) {
}
