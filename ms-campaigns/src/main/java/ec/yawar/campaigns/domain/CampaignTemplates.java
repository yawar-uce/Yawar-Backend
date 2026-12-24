package ec.yawar.campaigns.domain;

import java.util.List;
import java.util.Optional;

/** The catalogue of invitation texts. There is no free text: a campaign names one of these. */
public final class CampaignTemplates {

    private static final List<CampaignTemplate> CURRENT = List.of();

    private CampaignTemplates() {
    }

    /** The current version of each template, sorted by id. */
    public static List<CampaignTemplate> current() {
        return CURRENT;
    }

    public static Optional<CampaignTemplate> find(String id) {
        return Optional.empty();
    }
}
