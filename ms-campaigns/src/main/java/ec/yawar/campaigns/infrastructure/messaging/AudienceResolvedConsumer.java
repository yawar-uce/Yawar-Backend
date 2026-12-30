package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.CampaignAutomation;
import ec.yawar.campaigns.application.InvitationOutcomes;
import ec.yawar.campaigns.application.LaunchPages;
import ec.yawar.campaigns.domain.InvitationState;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The answers other services send to this one, in the queue {@code campaigns.commands}: the ones of ms-donors to
 * {@code donors.resolve-audience} (message {@code AudienceResolved} of docs/asyncapi/ms-campaigns.yaml) and the ones
 * of ms-notifications that tell how each invitation ended ({@code InvitationOutcome}, never with a donor). The platform runs {@link #handle} in the transaction of the idempotent inbox
 * insert: an answer delivered again changes nothing, and one that breaks the contract is dead-lettered at once (also
 * one that repeats a blood type, which the answer may never carry).
 */
@Component
public class AudienceResolvedConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.commands";
    public static final String EVENT_TYPE = "campaigns.audience-resolved";
    public static final String INVITATION_OUTCOME = "campaigns.invitation-outcome";

    private static final Logger log = LoggerFactory.getLogger(AudienceResolvedConsumer.class);
    private static final Set<String> COUNT_MEMBERS = Set.of("audienceId", "mode", "total");
    private static final Set<String> LAUNCH_MEMBERS =
            Set.of("audienceId", "mode", "total", "page", "pages", "donorIds");
    private static final int MOST_DONORS_IN_A_PAGE = 200;
    private static final Set<String> OUTCOME_MEMBERS = Set.of("invitationId", "outcome");
    /** The ends ms-notifications may tell. PENDING and CANCELLED are of this service alone. */
    private static final Set<InvitationState> OUTCOMES = Set.of(InvitationState.SENT, InvitationState.FAILED,
            InvitationState.SKIPPED_CONSENT, InvitationState.SKIPPED_OPT_OUT);

    private final CampaignAutomation automation;
    private final LaunchPages launchPages;
    private final InvitationOutcomes outcomes;

    AudienceResolvedConsumer(ConsumerSupport support, CampaignAutomation automation, LaunchPages launchPages,
                             InvitationOutcomes outcomes) {
        super(support);
        this.outcomes = outcomes;
        this.automation = automation;
        this.launchPages = launchPages;
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        if (INVITATION_OUTCOME.equals(envelope.eventType())) {
            invitationEnded(envelope);
            return;
        }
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

    private void invitationEnded(Envelope envelope) {
        Payloads payload = new Payloads(INVITATION_OUTCOME, envelope.payload());
        if (envelope.schemaVersion() != 1) {
            throw payload.invalid("unsupported schema version");
        }
        payload.onlyMembers(OUTCOME_MEMBERS);
        UUID invitationId = payload.uuid("invitationId");
        String told = payload.text("outcome");
        InvitationState outcome = OUTCOMES.stream().filter(state -> state.name().equals(told)).findFirst()
                .orElseThrow(() -> payload.invalid("outcome is not one of the contract"));
        boolean ended = outcomes.ended(invitationId, outcome, envelope.occurredAt());
        log.info("Invitation outcome {}: {} {}", envelope.eventId(), outcome,
                ended ? "recorded" : "ignored (the invitation had ended, or is not known)");
    }
}
