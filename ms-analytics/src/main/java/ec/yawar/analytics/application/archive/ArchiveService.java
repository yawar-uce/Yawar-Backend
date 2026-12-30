package ec.yawar.analytics.application.archive;

import ec.yawar.analytics.domain.indicators.Period;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.YearMonth;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Archives the months that ended, one Parquet file each, and restores them.
 *
 * <p>Archiving copies: it removes nothing from the history. Restoring writes the events of the file again, and the
 * history keeps one row per event, so restoring a month that is still there, or restoring twice, changes nothing.
 */
@Service
public class ArchiveService {

    private final EventArchive events;
    private final ArchiveStore store;
    private final Clock clock;

    public ArchiveService(EventArchive events, ArchiveStore store, Clock clock) {
        this.events = events;
        this.store = store;
        this.clock = clock;
    }

    /** The name of the file of a month: {@code events-2026-11.parquet}. */
    public static String nameOf(YearMonth month) {
        return "events-" + month + ".parquet";
    }

    /**
     * Writes the file of the month, replacing the one there was. A month without events writes nothing, so that the
     * file of a month whose events are no longer in the history is never replaced by an empty one.
     *
     * @throws ArchiveException the month has not ended, or the store failed
     */
    public ArchivedMonth archive(YearMonth month) {
        if (!month.isBefore(YearMonth.from(Period.today(clock)))) {
            throw new ArchiveException(ArchiveException.Reason.MONTH_NOT_OVER, month + " has not ended", null);
        }
        String name = nameOf(month);
        Path file = temporary();
        try {
            long written = events.export(month, file);
            if (written > 0) {
                store.save(name, file);
            }
            return new ArchivedMonth(month, name, written);
        } finally {
            delete(file);
        }
    }

    /** Archives the month before this one unless its file is already there; empty when there was nothing to do. */
    public Optional<ArchivedMonth> archiveLastMonthOnce() {
        YearMonth last = YearMonth.from(Period.today(clock)).minusMonths(1);
        if (store.exists(nameOf(last))) {
            return Optional.empty();
        }
        return Optional.of(archive(last));
    }

    /**
     * Puts the events of the file of that month back in the history.
     *
     * @throws ArchiveException there is no file of that month, or the store failed
     */
    public ArchivedMonth restore(YearMonth month) {
        String name = nameOf(month);
        Path file = temporary();
        try {
            if (!store.load(name, file)) {
                throw new ArchiveException(ArchiveException.Reason.NOT_ARCHIVED, "There is no " + name, null);
            }
            events.restore(file);
            return new ArchivedMonth(month, name, events.count(month));
        } finally {
            delete(file);
        }
    }

    private static Path temporary() {
        try {
            return Files.createTempFile("yawar-archive-", ".parquet");
        } catch (IOException e) {
            throw new ArchiveException(ArchiveException.Reason.STORE_FAILED, "No temporary file", e);
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException leftForTheSystemToClean) {
            // A temporary file that stays does no harm.
        }
    }
}
