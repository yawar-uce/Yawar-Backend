package ec.yawar.appointments.infrastructure.messaging;

import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Feeds the local eligibility projection from {@code donors.eligibility.changed} (C-05, ADR-048): the donor's
 * eligibility belongs to ms-donors, and this service never asks it.
 *
 * <p>The platform runs {@link #handle} in the same transaction as the idempotent inbox insert, so an event delivered
 * again is acknowledged without effect, and a failure rolls back the inbox row with the rest and goes through the
 * retry queue (dead-letter queue after 5 attempts). The row is written by
 * {@link EligibilityRepository#upsertIfNewer}: an event with an older or equal aggregate version changes nothing,
 * which also covers events that arrive out of order or twice with different ids. Nothing personal is logged: only the
 * event id and whether the event was applied.
 */
@Component
class EligibilityChangedConsumer extends BaseConsumer {

    static final String QUEUE = "appointments.eligibility";

    private static final Logger log = LoggerFactory.getLogger(EligibilityChangedConsumer.class);

    private final EligibilityRepository eligibilities;
    private final Counter applied;
    private final Counter stale;

    EligibilityChangedConsumer(ConsumerSupport support, EligibilityRepository eligibilities, MeterRegistry meters) {
        super(support);
        this.eligibilities = eligibilities;
        this.applied = counter(meters, "applied");
        this.stale = counter(meters, "stale");
    }

    private static Counter counter(MeterRegistry meters, String outcome) {
        return Counter.builder("yawar.appointments.eligibility.events")
                .description("donors.eligibility.changed events handled, by outcome (stale = older or equal version)")
                .tag("outcome", outcome).register(meters);
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        boolean changed = eligibilities.upsertIfNewer(EligibilityChangedMessage.from(envelope).toEligibility());
        (changed ? applied : stale).increment();
        log.debug("Eligibility event {} {}", envelope.eventId(), changed ? "applied" : "ignored (not newer)");
    }
}
