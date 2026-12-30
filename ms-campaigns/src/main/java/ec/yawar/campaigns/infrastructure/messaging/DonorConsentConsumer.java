package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.ForgetDonor;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The consents a donor withdraws in ms-donors ({@code donors.consent.revoked}). Without the permission to be contacted
 * (COMMUNICATIONS), or to have data processed at all (DATA_PROCESSING, which ms-donors revokes when the account is
 * deleted), this service forgets the donor. Any other purpose is not a reason to forget anybody. Only the two members
 * read here matter: the payload belongs to ms-donors. The platform runs {@link #handle} in the transaction of the
 * idempotent inbox insert.
 */
@Component
public class DonorConsentConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.donors";
    public static final String CONSENT_REVOKED = "donors.consent.revoked";

    private static final Logger log = LoggerFactory.getLogger(DonorConsentConsumer.class);
    private static final Set<String> PURPOSES_THAT_FORGET = Set.of("COMMUNICATIONS", "DATA_PROCESSING");

    private final ForgetDonor forgetDonor;

    DonorConsentConsumer(ConsumerSupport support, ForgetDonor forgetDonor) {
        super(support);
        this.forgetDonor = forgetDonor;
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payloads payload = new Payloads(CONSENT_REVOKED, envelope.payload());
        if (!CONSENT_REVOKED.equals(envelope.eventType())) {
            throw payload.invalid("unexpected event type");
        }
        UUID donorId = payload.uuid("donorId");
        String purpose = payload.text("purpose");
        boolean forgets = PURPOSES_THAT_FORGET.contains(purpose);
        if (forgets) {
            forgetDonor.forget(donorId);
        }
        // The event only: a donor is never written to a log.
        log.info("Consent revoked {}: {}", envelope.eventId(), forgets ? "a donor was forgotten" : "nothing to forget");
    }
}
