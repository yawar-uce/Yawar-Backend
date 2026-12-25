package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.LaunchSweep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the sweep of the launches every {@code yawar.campaigns.sweep-cron} (5 minutes; {@code -} turns it off). A run
 * that fails is logged and the next one tries again. Every replica may run it: what the sweep does is safe to repeat.
 */
@Component
public class LaunchSweepJob {

    private static final Logger log = LoggerFactory.getLogger(LaunchSweepJob.class);

    private final LaunchSweep sweep;

    LaunchSweepJob(LaunchSweep sweep) {
        this.sweep = sweep;
    }

    @Scheduled(cron = "${yawar.campaigns.sweep-cron:0 */5 * * * *}")
    void run() {
        try {
            LaunchSweep.Result result = sweep.sweep();
            if (result.closed() > 0 || result.stopped() > 0) {
                log.info("Sweep of the launches: {} campaign(s) closed with nobody to invite, {} invitation(s) of "
                        + "cancelled campaigns stopped", result.closed(), result.stopped());
            }
        } catch (RuntimeException e) {
            // The type is enough, and the next tick tries again.
            log.error("The sweep of the launches failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
    }
}
