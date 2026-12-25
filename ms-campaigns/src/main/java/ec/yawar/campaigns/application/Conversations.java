package ec.yawar.campaigns.application;

import ec.yawar.platform.tracing.Correlation;
import org.slf4j.MDC;

/**
 * The privacy rule of docs/asyncapi/ms-campaigns.yaml: a message with a donor id shares nothing with the messages that
 * name a campaign or a blood type, or the ledger of events would let anybody join the two.
 */
final class Conversations {

    private Conversations() {
    }

    /**
     * Runs the work with a new correlation id and without a cause, so what it writes to the outbox starts a
     * conversation of its own; then the ones of the caller come back.
     */
    static void ofItsOwn(Runnable work) {
        String correlation = MDC.get(Correlation.MDC_CORRELATION_ID);
        String causation = MDC.get(Correlation.MDC_CAUSATION_ID);
        MDC.put(Correlation.MDC_CORRELATION_ID, Correlation.newId());
        MDC.remove(Correlation.MDC_CAUSATION_ID);
        try {
            work.run();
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
