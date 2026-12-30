package ec.yawar.analytics.interfaces.cli;

import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchivedMonth;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * The command that archives or restores one month: the service started with
 * {@code --yawar.analytics.archive.command=archive|restore --yawar.analytics.archive.month=2026-11} does it and stops.
 * Without the first argument this class is not even created.
 */
public class ArchiveCommand implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ArchiveCommand.class);

    private final ArchiveService archive;
    private final String command;
    private final String month;
    private final Runnable stop;

    /** @param stop ends the process once the month is done */
    public ArchiveCommand(ArchiveService archive, String command, String month, Runnable stop) {
        this.archive = archive;
        this.command = command;
        this.month = month;
        this.stop = stop;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        YearMonth asked = month();
        switch (command == null ? "" : command) {
            case "archive" -> {
                ArchivedMonth done = archive.archive(asked);
                log.info("Archived {}: {} events in {}", done.month(), done.events(), done.name());
            }
            case "restore" -> {
                ArchivedMonth done = archive.restore(asked);
                log.info("Restored {} from {}: the history has {} events of that month", done.month(), done.name(),
                        done.events());
            }
            default -> throw new IllegalArgumentException(
                    "yawar.analytics.archive.command must be archive or restore");
        }
        stop.run();
    }

    private YearMonth month() {
        try {
            return YearMonth.parse(month == null ? "" : month);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("yawar.analytics.archive.month is required, as 2026-11", e);
        }
    }
}
