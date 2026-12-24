package ec.yawar.donors.infrastructure.messaging;

import ec.yawar.platform.tracing.Correlation;
import java.util.function.Supplier;
import org.slf4j.MDC;
import ec.yawar.donors.application.ResolveAudienceUseCase;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Answers the command {@code donors.resolve-audience} of ms-campaigns (YAW-407). The platform runs {@link #handle} in
 * the transaction of the idempotent inbox insert, so a command delivered again is acknowledged without a second answer,
 * and a failure (the donors changed while they were read, a lock, the database) rolls the answers back with the inbox
 * row and goes through the retry queue, the dead-letter queue after 5 attempts. A command that does not fit the
 * contract is dead-lettered at once.
 *
 * <p>The log line names the command and how many messages answered it: never the blood type, the point or a donor.
 * Rows whose blood type cannot be decrypted are left out of the audience and counted in
 * {@value #UNREADABLE_METRIC}; a retried command counts them again, so the metric says that such rows exist, not how
 * many.
 */
@Component
public class ResolveAudienceConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "donors.commands";
    /** Rows left out of an audience because their blood type could not be decrypted. */
    public static final String UNREADABLE_METRIC = "yawar.donors.audience.unreadable";

    private static final Logger log = LoggerFactory.getLogger(ResolveAudienceConsumer.class);

    private final ResolveAudienceUseCase resolveAudience;
    private final Counter unreadable;

    ResolveAudienceConsumer(ConsumerSupport support, ResolveAudienceUseCase resolveAudience, MeterRegistry meters) {
        super(support);
        this.resolveAudience = resolveAudience;
        this.unreadable = Counter.builder(UNREADABLE_METRIC)
                .description("Donor rows left out of an audience because their blood type could not be decrypted")
                .register(meters);
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        ResolveAudienceMessage command = ResolveAudienceMessage.from(envelope);
        Supplier<ResolveAudienceUseCase.Outcome> answer = () -> resolveAudience.execute(envelope.eventId(),
                command.audienceId(), command.mode(), command.bloodType(), command.pointId());
        ResolveAudienceUseCase.Outcome outcome =
                command.mode() == ResolveAudienceUseCase.Mode.LAUNCH ? inAConversationOfItsOwn(answer) : answer.get();
        if (outcome.unreadable() > 0) {
            unreadable.increment(outcome.unreadable());
            log.warn("Audience command {}: {} donor row(s) could not be decrypted and were left out",
                    envelope.eventId(), outcome.unreadable());
        }
        log.info("Audience command {} ({}) answered with {} message(s)", envelope.eventId(), command.mode(),
                outcome.answers());
    }

    /**
     * The pages of a launch hold donor ids. While they are written the correlation id is a new one and there is no
     * cause, so their envelopes share nothing with the launch that asked: otherwise the ledger of events would let
     * anybody join those donors to the blood type of a campaign.
     */
    private static <T> T inAConversationOfItsOwn(Supplier<T> work) {
        String correlation = MDC.get(Correlation.MDC_CORRELATION_ID);
        String causation = MDC.get(Correlation.MDC_CAUSATION_ID);
        MDC.put(Correlation.MDC_CORRELATION_ID, Correlation.newId());
        MDC.remove(Correlation.MDC_CAUSATION_ID);
        try {
            return work.get();
        } finally {
            restore(Correlation.MDC_CORRELATION_ID, correlation);
            restore(Correlation.MDC_CAUSATION_ID, causation);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, value);
        }
    }
}
