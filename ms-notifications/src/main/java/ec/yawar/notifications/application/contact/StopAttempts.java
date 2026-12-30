package ec.yawar.notifications.application.contact;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Port to the count of requests to stop the invitations that each address made. Nobody has to sign in to ask. */
public interface StopAttempts {

    /**
     * Counts one more request of that address.
     *
     * @return how long that address has to wait, or empty when the request may go on
     */
    Optional<Duration> count(String address, Instant now);
}
