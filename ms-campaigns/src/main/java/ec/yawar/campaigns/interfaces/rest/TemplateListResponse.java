package ec.yawar.campaigns.interfaces.rest;

import ec.yawar.campaigns.domain.CampaignTemplate;
import java.util.List;

/** The fixed texts of the invitations (schema {@code TemplateList}). */
record TemplateListResponse(List<CampaignTemplate> items) {
}
