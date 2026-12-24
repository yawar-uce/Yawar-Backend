package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.springframework.stereotype.Component;

/** The answers of ms-donors to {@code donors.resolve-audience}. */
@Component
public class AudienceResolvedConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.commands";
    public static final String EVENT_TYPE = "campaigns.audience-resolved";

    AudienceResolvedConsumer(ConsumerSupport support, CampaignAutomation automation) {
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
