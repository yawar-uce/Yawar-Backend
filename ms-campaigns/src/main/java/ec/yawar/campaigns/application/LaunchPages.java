package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.DonorKeys;
import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** The pages with the donors a launched campaign may invite. */
@Service
public class LaunchPages {

    /** What a page did. */
    public enum Outcome {
        INVITED, REPEATED, IGNORED
    }

    /** @param invitations how many invitations the page created */
    public record Result(Outcome outcome, int invitations) {
    }

    LaunchPages(CampaignStore store, Invitations invitations, Contacts contacts, DonorKeys keys, Outbox outbox,
                CampaignResults results, InvitationSettings settings, Clock clock) {
    }

    /** Runs inside the transaction of the consumer. */
    public Result page(UUID launchId, int page, int pages, List<UUID> donorIds) {
        return new Result(Outcome.IGNORED, 0);
    }
}
