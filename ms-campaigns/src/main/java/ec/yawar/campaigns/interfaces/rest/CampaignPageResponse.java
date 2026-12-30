package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.application.port.CampaignStore;
import java.util.List;

/** One page of campaigns (schema {@code CampaignPage}). */
record CampaignPageResponse(List<CampaignResponse> items, int page, int size, long totalItems, int totalPages) {

    /** @param exact false for who must not learn a number between 1 and 4 */
    static CampaignPageResponse of(CampaignStore.Page found, int page, int size, boolean exact) {
        return new CampaignPageResponse(
                found.items().stream().map(campaign -> CampaignResponse.of(campaign, exact)).toList(), page, size,
                found.total(), (int) ((found.total() + size - 1) / size));
    }
}
