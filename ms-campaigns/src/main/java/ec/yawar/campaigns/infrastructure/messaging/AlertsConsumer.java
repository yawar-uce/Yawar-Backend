package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The alerts that create a draft: {@code inventory.stock.critical} (for the bank of the alert) and
 * {@code analytics.shortage.predicted} (for every point). Only what a draft needs is read, and a member this service
 * does not know is ignored: the payloads belong to their producers. The platform runs {@link #handle} in the
 * transaction of the idempotent inbox insert, so the same alert delivered again creates nothing; when two different
 * alerts race for the same blood type and point the unique index lets one in and the other is delivered again, to
 * find the draft of the first.
 */
@Component
public class AlertsConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.alerts";
    public static final String STOCK_CRITICAL = "inventory.stock.critical";
    public static final String SHORTAGE_PREDICTED = "analytics.shortage.predicted";

    private static final Logger log = LoggerFactory.getLogger(AlertsConsumer.class);

    private final CampaignAutomation automation;

    AlertsConsumer(ConsumerSupport support, CampaignAutomation automation) {
        super(support);
        this.automation = automation;
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payloads payload = new Payloads(String.valueOf(envelope.eventType()), envelope.payload());
        CampaignAutomation.Draft outcome = switch (String.valueOf(envelope.eventType())) {
            // ms-inventory sends no demo mark today; when it does, the draft carries it.
            case STOCK_CRITICAL -> automation.stockCritical(payload.bloodType("bloodType"), payload.uuid("bankId"),
                    payload.has("demo") && payload.bool("demo"));
            case SHORTAGE_PREDICTED -> automation.shortagePredicted(payload.bloodType("bloodType"),
                    payload.date("weekStart"), payload.bool("demo"));
            default -> throw payload.invalid("unexpected event type");
        };
        log.info("Alert {} ({}): {}", envelope.eventId(), envelope.eventType(), outcome);
    }
}
