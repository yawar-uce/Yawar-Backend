package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.application.port.CampaignStore;
import java.util.List;

/** One page of campaigns (schema {@code CampaignPage}). */
record CampaignPageResponse(List<CampaignResponse> items, int page, int size, long totalItems, int totalPages) {

    static CampaignPageResponse of(CampaignStore.Page found, int page, int size) {
        return new CampaignPageResponse(found.items().stream().map(CampaignResponse::of).toList(), page, size,
                found.total(), (int) ((found.total() + size - 1) / size));
    }
}
