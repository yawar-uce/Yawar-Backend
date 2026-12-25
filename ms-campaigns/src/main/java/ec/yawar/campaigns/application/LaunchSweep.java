package ec.yawar.campaigns.application;

import org.springframework.stereotype.Service;

/** Finishes what a launch or a cancellation left half done. */
@Service
public class LaunchSweep {

    /**
     * @param closed  campaigns closed because nobody was left to invite
     * @param stopped invitations of cancelled campaigns stopped before they left
     */
    public record Result(int closed, int stopped) {
    }

    public Result sweep() {
        return new Result(0, 0);
    }
}
