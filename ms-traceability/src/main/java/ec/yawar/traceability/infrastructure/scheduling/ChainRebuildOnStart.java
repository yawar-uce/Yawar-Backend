package ec.yawar.traceability.infrastructure.scheduling;

import ec.yawar.traceability.application.chain.RebuildChains;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** After a deployment that reads the events in another way, one replica builds the chains again from the ledger. */
@Component
class ChainRebuildOnStart {

    private static final Logger log = LoggerFactory.getLogger(ChainRebuildOnStart.class);

    private final AdvisoryLock lock;
    private final RebuildChains rebuild;

    ChainRebuildOnStart(AdvisoryLock lock, RebuildChains rebuild) {
        this.lock = lock;
        this.rebuild = rebuild;
    }

    @EventListener(ApplicationReadyEvent.class)
    void started() {
        try {
            if (lock.runExclusively("traceability-chain-rebuild", rebuild::runIfOutdated).orElse(false)) {
                log.info("Chains built again from the ledger, version {}", RebuildChains.VERSION);
            }
        } catch (RuntimeException e) {
            log.error("The chains could not be built again; they stay as they were until the next start", e);
        }
    }
}
