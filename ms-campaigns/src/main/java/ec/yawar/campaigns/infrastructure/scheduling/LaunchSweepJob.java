package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.LaunchSweep;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs the sweep of the launches. */
@Component
public class LaunchSweepJob {

    LaunchSweepJob(LaunchSweep sweep) {
    }

    @Scheduled(cron = "${yawar.campaigns.sweep-cron:0 */5 * * * *}")
    void run() {
    }
}
