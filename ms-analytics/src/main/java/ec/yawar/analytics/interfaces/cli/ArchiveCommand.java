package ec.yawar.analytics.interfaces.cli;

import ec.yawar.analytics.application.archive.ArchiveService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/** The command that archives or restores one month. */
public class ArchiveCommand implements ApplicationRunner {

    public ArchiveCommand(ArchiveService archive, String command, String month, Runnable stop) {
    }

    @Override
    public void run(ApplicationArguments arguments) {
    }
}
