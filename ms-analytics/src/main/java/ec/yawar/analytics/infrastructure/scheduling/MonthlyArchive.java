package ec.yawar.analytics.infrastructure.scheduling;

import ec.yawar.analytics.application.archive.ArchiveException;
import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Archives the month that ended. Every replica tries, and every day: once the file of the month is there nothing is
 * done, and a day on which it could not be written is made up for the next. Two replicas at once write the same file.
 */
@Component
public class MonthlyArchive {

    private static final Logger log = LoggerFactory.getLogger(MonthlyArchive.class);

    private final ArchiveService archive;

    public MonthlyArchive(ArchiveService archive) {
        this.archive = archive;
    }

    @Scheduled(cron = "${yawar.analytics.archive.cron:0 30 6 * * *}", zone = "America/Guayaquil")
    public void archive() {
        try {
            archive.archiveLastMonthOnce().ifPresent(month ->
                    log.info("Archived {}: {} events in {}", month.month(), month.events(), month.name()));
        } catch (AnalyticsUnavailableException e) {
            log.warn("The month that ended could not be archived now (history not available); the next time will");
        } catch (ArchiveException e) {
            log.warn("The month that ended could not be archived now ({}); the next time will", e.reason());
        }
    }
}
