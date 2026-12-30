package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.campaigns.application.LaunchPages;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The answers of ms-donors to {@code donors.resolve-audience} (message {@code AudienceResolved} of
 * docs/asyncapi/ms-campaigns.yaml). The platform runs {@link #handle} in the transaction of the idempotent inbox
 * insert: an answer delivered again changes nothing, and one that breaks the contract is dead-lettered at once (also
 * one that repeats a blood type, which the answer may never carry).
 */
@Component
public class AudienceResolvedConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.commands";
    public static final String EVENT_TYPE = "campaigns.audience-resolved";

    private static final Logger log = LoggerFactory.getLogger(AudienceResolvedConsumer.class);
    private static final Set<String> COUNT_MEMBERS = Set.of("audienceId", "mode", "total");
    private static final Set<String> LAUNCH_MEMBERS =
            Set.of("audienceId", "mode", "total", "page", "pages", "donorIds");
    private static final int MOST_DONORS_IN_A_PAGE = 200;

    private final CampaignAutomation automation;
    private final LaunchPages launchPages;

    AudienceResolvedConsumer(ConsumerSupport support, CampaignAutomation automation, LaunchPages launchPages) {
        super(support);
        this.automation = automation;
        this.launchPages = launchPages;
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payloads payload = new Payloads(EVENT_TYPE, envelope.payload());
        if (!EVENT_TYPE.equals(envelope.eventType())) {
            throw payload.invalid("unexpected event type");
        }
        if (envelope.schemaVersion() != 1) {
            throw payload.invalid("unsupported schema version");
        }
        UUID audienceId = payload.uuid("audienceId");
        switch (payload.text("mode")) {
            case "COUNT" -> {
                payload.onlyMembers(COUNT_MEMBERS);
                automation.counted(audienceId, payload.notNegative("total"));
                log.info("Audience answer {}: the number of a campaign arrived", envelope.eventId());
            }
            case "LAUNCH" -> {
                payload.onlyMembers(LAUNCH_MEMBERS);
                payload.notNegative("total");
                int page = payload.notNegative("page");
                int pages = payload.positive("pages");
                if (page >= pages) {
                    throw payload.invalid("page is past the last one");
                }
                LaunchPages.Result result = launchPages.page(audienceId, page, pages,
                        payload.uuids("donorIds", MOST_DONORS_IN_A_PAGE));
                // The numbers only: a donor is never written to a log.
                log.info("Audience answer {}: page {} of {} of a launch, {} with {} invitation(s)",
                        envelope.eventId(), page + 1, pages, result.outcome(), result.invitations());
            }
            default -> throw payload.invalid("mode is not one of the contract");
        }
    }
}
