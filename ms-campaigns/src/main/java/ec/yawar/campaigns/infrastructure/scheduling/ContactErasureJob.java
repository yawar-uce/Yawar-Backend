package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.ContactErasure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the erasure of old contacts every {@code yawar.campaigns.invitations.erase-cron} (once a night; {@code -} turns
 * it off). A run that fails is logged and the next one tries again. Every replica may run it: what it does is safe to
 * repeat.
 */
@Component
public class ContactErasureJob {

    private static final Logger log = LoggerFactory.getLogger(ContactErasureJob.class);

    private final ContactErasure erasure;

    ContactErasureJob(ContactErasure erasure) {
        this.erasure = erasure;
    }

    @Scheduled(cron = "${yawar.campaigns.invitations.erase-cron:0 30 3 * * *}")
    void run() {
        try {
            ContactErasure.Result result = erasure.run();
            if (result.campaigns() > 0) {
                log.info("Erasure of old contacts: {} campaign(s) that ended {} days ago, {} invitation(s) now of nobody",
                        result.campaigns(), ContactErasure.KEPT.toDays(), result.invitations());
            }
        } catch (RuntimeException e) {
            // The type is enough, and the next tick tries again.
            log.error("The erasure of old contacts failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
    }
}
