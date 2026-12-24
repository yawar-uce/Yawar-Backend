package ec.yawar.notifications.application.inbox;

import java.util.Set;

/**
 * Who reads, as the token says.
 *
 * @param site the claim {@code site}; only the role hospital needs it
 */
public record Reader(String userId, Set<String> roles, String site) {
}
