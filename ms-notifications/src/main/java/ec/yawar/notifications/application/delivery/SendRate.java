package ec.yawar.notifications.application.delivery;

import ec.yawar.notifications.domain.contact.Channel;
import java.time.Duration;

/** Port to the rate of each channel, one for all the replicas. */
public interface SendRate {

    /** @return false when the channel is paused or has no turns left for now */
    boolean take(Channel channel);

    void pause(Channel channel, Duration time);
}
