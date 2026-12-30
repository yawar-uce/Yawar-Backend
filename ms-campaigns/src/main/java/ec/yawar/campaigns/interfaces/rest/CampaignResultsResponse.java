package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.application.CampaignService.Results;
import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.Total;
import java.time.Instant;
import java.util.UUID;
import java.util.function.IntFunction;

/** What a campaign achieved (schema {@code CampaignResults}): totals only, never a donor. */
record CampaignResultsResponse(UUID campaignId, CampaignStatus status, Total recipients, Total pending, Total invited,
                               Total notSent, Total appointments, Total donations, Instant updatedAt) {

    /** @param exact false for who must not learn a number between 1 and 4 */
    static CampaignResultsResponse of(Results results, boolean exact) {
        IntFunction<Total> shown = exact ? Total::exact : Total::safe;
        Totals totals = results.totals();
        return new CampaignResultsResponse(results.campaign().id(), results.campaign().status(),
                shown.apply(totals.recipients()), shown.apply(totals.pending()), shown.apply(totals.invited()),
                shown.apply(totals.notSent()), shown.apply(totals.appointments()), shown.apply(totals.donations()),
                results.readAt());
    }
}
