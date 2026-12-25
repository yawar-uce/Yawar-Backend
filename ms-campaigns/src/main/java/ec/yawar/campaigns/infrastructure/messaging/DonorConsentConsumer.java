package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.ForgetDonor;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.springframework.stereotype.Component;

/** The consents a donor withdraws in ms-donors. */
@Component
public class DonorConsentConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.donors";
    public static final String CONSENT_REVOKED = "donors.consent.revoked";

    DonorConsentConsumer(ConsumerSupport support, ForgetDonor forgetDonor) {
        super(support);
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
    }
}
