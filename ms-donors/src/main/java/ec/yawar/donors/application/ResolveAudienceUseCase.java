package ec.yawar.donors.application;

import ec.yawar.donors.application.port.AudienceCandidates;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers the command {@code donors.resolve-audience} of ms-campaigns (YAW-407) with the command
 * {@code campaigns.audience-resolved}, through the outbox and in the transaction of the caller (the consumer's, with
 * the inbox row: a command delivered again never gets here).
 *
 * <p>The donors are read in pages and only counted; a launch reads them a second time to write its pages of
 * {@value #IDS_PER_PAGE} ids. The two readings are two statements, so a donor may change in between (a consent, a
 * donation): then the numbers differ, {@link AudienceChangedException} rolls everything back and the command is
 * retried. The answer never repeats the blood type, and the type is in no log and in no exception.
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
     * @param commandId id of the command, named as the cause of a count (never of a page with donor ids)
     * @param pointId   preferred point of the donors, or {@code null} for every point
     */
    @Transactional
    public Outcome execute(UUID commandId, UUID audienceId, Mode mode, BloodType type, UUID pointId) {
        long total = 0;
        int unreadable = 0;
        UUID after = null;
        AudienceCandidates.Page read;
        do {
            read = candidates.next(type, pointId, after, AudienceCandidates.PAGE_SIZE);
            total += read.donors().size();
            unreadable += read.unreadable();
            after = read.last();
        } while (read.more());

        if (mode == Mode.COUNT) {
            // A number names nobody: it says which command it answers.
            outbox.append(OutboxMessage.command(ANSWER, "audience", audienceId.toString(), 1,
                    new Counted(audienceId, mode, total)).withCausationId(commandId.toString()));
            return new Outcome(total, 1, unreadable);
        }
        return new Outcome(total, answerInPages(audienceId, type, pointId, total), unreadable);
    }

    /**
     * Reads the donors a second time and writes a page whenever {@value #IDS_PER_PAGE} ids are waiting, so at most one
     * page read and one page to answer are in memory. Every page needs the total, which is why the count comes first.
     */
    private int answerInPages(UUID audienceId, BloodType type, UUID pointId, long total) {
        int pages = (int) Math.max(1, (total + IDS_PER_PAGE - 1) / IDS_PER_PAGE);
        List<UUID> waiting = new ArrayList<>(IDS_PER_PAGE);
        int page = 0;
        long found = 0;
        UUID after = null;
        AudienceCandidates.Page read;
        do {
            read = candidates.next(type, pointId, after, AudienceCandidates.PAGE_SIZE);
            for (UUID donor : read.donors()) {
                found++;
                waiting.add(donor);
                // A donor too many: the audience grew. Stop before writing a page the count did not announce.
                if (found > total) {
                    throw new AudienceChangedException();
                }
                if (waiting.size() == IDS_PER_PAGE) {
                    page(new PageOfDonors(audienceId, Mode.LAUNCH, total, page++, pages, List.copyOf(waiting)));
                    waiting.clear();
                }
            }
            after = read.last();
        } while (read.more());
        if (found != total) {
            throw new AudienceChangedException();
        }
        if (!waiting.isEmpty() || total == 0) {
            page(new PageOfDonors(audienceId, Mode.LAUNCH, total, page++, pages, List.copyOf(waiting)));
        }
        return page;
    }

    /**
     * A page holds donor ids, so it names no cause: nothing in its envelope may tie those donors to the launch that
     * asked, and through it to a blood type (the privacy rule of docs/asyncapi/ms-campaigns.yaml). The caller gives the
     * pages a correlation id of their own for the same reason. The version of the envelope is the page number plus 1.
     */
    private void page(PageOfDonors page) {
        outbox.append(OutboxMessage.command(ANSWER, "audience", page.audienceId().toString(), page.page() + 1, page));
    }

    /** The donors changed between the count and the pages of a launch: nothing was answered, the command is retried. */
    public static class AudienceChangedException extends RuntimeException {
    }
}
