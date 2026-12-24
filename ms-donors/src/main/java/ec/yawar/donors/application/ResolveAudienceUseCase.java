package ec.yawar.donors.application;

import ec.yawar.donors.application.port.AudienceCandidates;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.platform.outbox.Outbox;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers the command {@code donors.resolve-audience} of ms-campaigns (YAW-407) with the command
 * {@code campaigns.audience-resolved}, through the outbox.
 */
@Service
public class ResolveAudienceUseCase {

    public static final String ANSWER = "campaigns.audience-resolved";
    /** Donor ids per answer of a launch. */
    public static final int IDS_PER_PAGE = 200;

    public enum Mode {
        /** Only the number of donors. */
        COUNT,
        /** The number and the ids, in pages. */
        LAUNCH
    }

    /** Answer of a count. The blood type is not repeated: only ms-campaigns knows what the audience was for. */
    public record Counted(UUID audienceId, Mode mode, long total) {
    }

    /** One page of the answer of a launch; every page repeats {@code total} and {@code pages}. */
    public record PageOfDonors(UUID audienceId, Mode mode, long total, int page, int pages, List<UUID> donorIds) {
    }

    /**
     * @param total      donors selected
     * @param answers    messages written to the outbox
     * @param unreadable rows left out because their blood type could not be decrypted
     */
    public record Outcome(long total, int answers, int unreadable) {
    }

    private final AudienceCandidates candidates;
    private final Outbox outbox;

    public ResolveAudienceUseCase(AudienceCandidates candidates, Outbox outbox) {
        this.candidates = candidates;
        this.outbox = outbox;
    }

    /**
     * @param commandId id of the command, the cause of every answer
     * @param pointId   preferred point of the donors, or {@code null} for every point
     */
    @Transactional
    public Outcome execute(UUID commandId, UUID audienceId, Mode mode, BloodType type, UUID pointId) {
        return new Outcome(0, 0, 0);
    }

    /** The donors changed between the count and the pages of a launch: nothing was answered, the command is retried. */
    public static class AudienceChangedException extends RuntimeException {
    }
}
