package ec.yawar.campaigns.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * A donation campaign for one blood type and one point (or every point, {@code pointId} null). Immutable: every
 * change gives a new value with the next version, and a change the status does not allow throws
 * {@link InvalidCampaignTransitionException}.
 *
 * @param templateVersion version of the text; fixed at the launch
 * @param forecastWeek    only for a campaign born from a forecast: Monday of the week the shortage is expected in
 * @param closesAt        when an ACTIVE campaign closes by itself
 */
public record Campaign(UUID id, CampaignStatus status, CampaignOrigin origin, boolean demo, BloodType bloodType,
                       UUID pointId, String templateId, int templateVersion, int durationDays, LocalDate forecastWeek,
                       Audience audience, Instant createdAt, Instant launchedAt, Instant closesAt, Instant closedAt,
                       CloseReason closeReason, Instant cancelledAt, long version) {

    public static final int DEFAULT_DURATION_DAYS = 14;
    public static final int MAX_DURATION_DAYS = 60;

    /** What staff or an alert decides about a campaign that is not launched yet. */
    public record Definition(BloodType bloodType, UUID pointId, CampaignTemplate template, int durationDays) {

        public Definition {
            Objects.requireNonNull(bloodType, "bloodType");
            Objects.requireNonNull(template, "template");
            if (durationDays < 1 || durationDays > MAX_DURATION_DAYS) {
                throw new IllegalArgumentException("durationDays must be between 1 and " + MAX_DURATION_DAYS);
            }
        }
    }

    /** A new campaign, DRAFT, whose number of donors was just asked for with {@code audienceRequestId}. */
    public static Campaign draft(UUID id, CampaignOrigin origin, boolean demo, Definition definition,
                                 LocalDate forecastWeek, UUID audienceRequestId, Instant now) {
        return new Campaign(id, CampaignStatus.DRAFT, origin, demo, definition.bloodType(), definition.pointId(),
                definition.template().id(), definition.template().version(), definition.durationDays(), forecastWeek,
                Audience.pending(audienceRequestId), now, null, null, null, null, null, 1);
    }

    /**
     * Changes what the campaign asks for. With another blood type or point the number is no longer valid: the campaign
     * goes back to DRAFT and waits for {@code audienceRequestId}. With the same ones it keeps its status and its number
     * (or the question it is waiting for), and {@code audienceRequestId} is not used.
     */
    public Campaign edit(Definition definition, UUID audienceRequestId) {
        requireNotLaunched();
        boolean sameDonors = bloodType == definition.bloodType() && Objects.equals(pointId, definition.pointId());
        return new Campaign(id, sameDonors ? status : CampaignStatus.DRAFT, origin, demo, definition.bloodType(),
                definition.pointId(), definition.template().id(), definition.template().version(),
                definition.durationDays(), forecastWeek, sameDonors ? audience : Audience.pending(audienceRequestId),
                createdAt, null, null, null, null, null, version + 1);
    }

    /**
     * The number is asked for again: DRAFT until it arrives. A draft is already waiting for its number, so asking
     * changes nothing (the same instance).
     */
    public Campaign recount(UUID audienceRequestId) {
        requireNotLaunched();
        if (status == CampaignStatus.DRAFT) {
            return this;
        }
        return with(CampaignStatus.DRAFT, Audience.pending(audienceRequestId));
    }

    /**
     * The number arrived. Only the answer to the question in flight counts: one to an older question, a repeated one,
     * or one that arrives after a cancellation leaves the campaign as it is (the same instance).
     */
    public Campaign counted(UUID audienceRequestId, int total, Instant now) {
        if (status != CampaignStatus.DRAFT || !Objects.equals(audience.requestId(), audienceRequestId)) {
            return this;
        }
        return with(CampaignStatus.READY, Audience.counted(total, now));
    }

    /**
     * @param currentTemplate the text as it is today: the version that goes out is the one of the launch
     * @param launchRequestId the question the launch asks ms-donors (who to invite); its pages find the campaign by it
     * @throws CampaignWithoutRecipientsException the number is zero
     */
    public Campaign launch(CampaignTemplate currentTemplate, UUID launchRequestId, Instant now) {
        if (status != CampaignStatus.READY) {
            throw new InvalidCampaignTransitionException(status, CampaignStatus.ACTIVE);
        }
        if (audience.total() == null || audience.total() == 0) {
            throw new CampaignWithoutRecipientsException();
        }
        return new Campaign(id, CampaignStatus.ACTIVE, origin, demo, bloodType, pointId, templateId,
                currentTemplate.version(), durationDays, forecastWeek,
                new Audience(Audience.Status.COUNTED, audience.total(), audience.countedAt(), launchRequestId), createdAt, now,
                now.plus(Duration.ofDays(durationDays)), null, null, null, version + 1);
    }

    public Campaign cancel(Instant now) {
        if (!status.open()) {
            throw new InvalidCampaignTransitionException(status, CampaignStatus.CANCELLED);
        }
        return new Campaign(id, CampaignStatus.CANCELLED, origin, demo, bloodType, pointId, templateId,
                templateVersion, durationDays, forecastWeek, audience, createdAt, launchedAt, closesAt, null, null, now,
                version + 1);
    }

    public Campaign close(CloseReason reason, Instant now) {
        if (status != CampaignStatus.ACTIVE) {
            throw new InvalidCampaignTransitionException(status, CampaignStatus.CLOSED);
        }
        return new Campaign(id, CampaignStatus.CLOSED, origin, demo, bloodType, pointId, templateId, templateVersion,
                durationDays, forecastWeek, audience, createdAt, launchedAt, closesAt, now, reason, null, version + 1);
    }

    /** True for an ACTIVE campaign whose last day has passed. */
    public boolean expired(Instant now) {
        return status == CampaignStatus.ACTIVE && !now.isBefore(closesAt);
    }

    private void requireNotLaunched() {
        if (status != CampaignStatus.DRAFT && status != CampaignStatus.READY) {
            throw new InvalidCampaignTransitionException(status, CampaignStatus.DRAFT);
        }
    }

    private Campaign with(CampaignStatus newStatus, Audience newAudience) {
        return new Campaign(id, newStatus, origin, demo, bloodType, pointId, templateId, templateVersion, durationDays,
                forecastWeek, newAudience, createdAt, launchedAt, closesAt, closedAt, closeReason, cancelledAt,
                version + 1);
    }
}
