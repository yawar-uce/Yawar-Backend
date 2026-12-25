package ec.yawar.analytics.application.archive;

import java.time.Clock;
import java.time.YearMonth;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Archives the months that ended and restores them. */
@Service
public class ArchiveService {

    public ArchiveService(EventArchive events, ArchiveStore store, Clock clock) {
    }

    public ArchivedMonth archive(YearMonth month) {
        return new ArchivedMonth(month, "", -1);
    }

    public Optional<ArchivedMonth> archiveLastMonthOnce() {
        return Optional.empty();
    }

    public ArchivedMonth restore(YearMonth month) {
        return new ArchivedMonth(month, "", -1);
    }
}
