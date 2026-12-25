package ec.yawar.analytics.infrastructure.scheduling;

import ec.yawar.analytics.application.archive.ArchiveService;
import org.springframework.stereotype.Component;

/** Archives the month that ended. */
@Component
public class MonthlyArchive {

    public MonthlyArchive(ArchiveService archive) {
    }

    public void archive() {
    }
}
