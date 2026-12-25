package ec.yawar.analytics.interfaces.cli;

import ec.yawar.analytics.application.demo.DemoDataService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * The command that generates the fictitious demand: the service started with
 * {@code --yawar.analytics.demo.generate=true} writes the data and stops. Without that argument this class is not
 * even created, so a normal start never generates anything.
 */
public class DemoDataCommand implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataCommand.class);

    private final DemoDataService demoData;
    private final Runnable stop;

    /** @param stop ends the process once the data are written */
    public DemoDataCommand(DemoDataService demoData, Runnable stop) {
        this.demoData = demoData;
        this.stop = stop;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        int rows = demoData.generate();
        log.info("Fictitious demand generated: {} rows of the dataset DEMO", rows);
        stop.run();
    }
}
