package ec.yawar.notifications.domain.message;

import java.util.UUID;

/** What a hospital asked for. Type and component are the codes of ms-distribution. */
public record Order(UUID requestId, String bloodType, String component, int quantity) {
}
