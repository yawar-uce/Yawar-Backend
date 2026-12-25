package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.ContactErasure;
import org.springframework.stereotype.Component;

/** Will run the erasure of old contacts. Nothing is scheduled yet. */
@Component
public class ContactErasureJob {

    ContactErasureJob(ContactErasure erasure) {
        // Not used yet.
    }

    void run() {
        // Nothing yet.
    }
}
