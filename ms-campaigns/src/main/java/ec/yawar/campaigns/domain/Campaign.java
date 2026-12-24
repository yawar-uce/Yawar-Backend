package ec.yawar.campaigns.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A donation campaign for one blood type and one point (or every point). Immutable: every change gives a new value
 * with the next version.
 */
public record Campaign(UUID id, CampaignStatus status, CampaignOrigin origin, boolean demo, BloodType bloodType,
                       UUID pointId, String templateId, int templateVersion, int durationDays, LocalDate forecastWeek,
                       Audience audience, Instant createdAt, Instant launchedAt, Instant closesAt, Instant closedAt,
                       CloseReason closeReason, Instant cancelledAt, long version) {

    public static final int DEFAULT_DURATION_DAYS = 14;
    public static final int MAX_DURATION_DAYS = 60;

    /** What staff or an alert decides about a campaign that is not launched yet. */
    public record Definition(BloodType bloodType, UUID pointId, CampaignTemplate template, int durationDays) {
    }

    public static Campaign draft(UUID id, CampaignOrigin origin, boolean demo, Definition definition,
                                 LocalDate forecastWeek, UUID audienceRequestId, Instant now) {
        return new Campaign(id, null, origin, demo, null, null, null, 0, 0, null, null, null, null, null, null, null,
                null, 0);
    }

    public Campaign edit(Definition definition, UUID audienceRequestId) {
        return this;
    }

    public Campaign recount(UUID audienceRequestId) {
        return this;
    }

    public Campaign counted(UUID audienceRequestId, int total, Instant now) {
        return this;
    }

    public Campaign launch(CampaignTemplate currentTemplate, Instant now) {
        return this;
    }

    public Campaign cancel(Instant now) {
        return this;
    }

    public Campaign close(CloseReason reason, Instant now) {
        return this;
    }

    public boolean expired(Instant now) {
        return false;
    }
}
