package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.springframework.stereotype.Component;

/** The alerts that create a draft: a stock below its minimum and a shortage forecast. */
@Component
public class AlertsConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.alerts";
    public static final String STOCK_CRITICAL = "inventory.stock.critical";
    public static final String SHORTAGE_PREDICTED = "analytics.shortage.predicted";

    AlertsConsumer(ConsumerSupport support, CampaignAutomation automation) {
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
