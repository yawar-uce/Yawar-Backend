package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.springframework.stereotype.Component;

/** Consumer of the command {@code donors.resolve-audience} (YAW-407). */
@Component
public class ResolveAudienceConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "donors.commands";
    /** Rows left out of an audience because their blood type could not be decrypted. */
    public static final String UNREADABLE_METRIC = "yawar.donors.audience.unreadable";

    ResolveAudienceConsumer(ConsumerSupport support) {
        super(support);
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        // Nothing yet.
    }
}
