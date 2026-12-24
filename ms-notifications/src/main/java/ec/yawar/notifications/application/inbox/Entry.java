package ec.yawar.notifications.application.inbox;

import ec.yawar.notifications.domain.message.Message;
import java.time.Instant;
import java.util.UUID;

/**
 * A message in the inbox of somebody.
 *
 * @param readAt null while that person has not read it
 */
public record Entry(UUID id, Message message, Instant createdAt, Instant readAt) {
}
