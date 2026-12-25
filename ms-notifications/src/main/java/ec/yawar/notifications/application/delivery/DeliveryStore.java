package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.application.recipient.DonorData;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Kind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port to the messages that go out of the app. When an account is deleted what is pending is cancelled and the rest
 * stays without the donor. What was cancelled in the meantime is never changed by the result of a try.
 */
public interface DeliveryStore extends DonorData {

    /** Nothing happens when that source already goes to the donor by that channel. */
    void add(String source, UUID notificationId, UUID donorId, Kind kind, Channel channel, Instant expiresAt,
            Instant now);

    /** Takes the oldest one whose time has come, that no other replica has, until {@code until}. */
    Optional<Delivery> take(Channel channel, Instant now, Instant until);

    boolean sent(UUID id, Instant now);

    boolean failed(UUID id, int attempts, String error);

    void tryAgain(UUID id, int attempts, String error, Instant at);

    void cancel(UUID id);

    /** The pending ones of the donor that come from that source. */
    void cancelBySource(UUID donorId, String source);

    /** The sources of the pending ones of the donor that are of that kind. */
    List<String> pendingSources(UUID donorId, Kind kind);
}
