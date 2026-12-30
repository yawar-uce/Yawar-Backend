package ec.yawar.campaigns.application.port;

import java.time.Instant;
import java.util.UUID;

/** The commands {@code notifications.send-invitation} that wait in the outbox: the only place that holds donor ids. */
public interface InvitationCommands {

    /**
     * Stops the invitations of a campaign that have not left: their commands are taken out of the outbox, they become
     * CANCELLED and their donors are free for another campaign. A command that left, or that is leaving right now, is
     * not touched. Safe to repeat.
     *
     * @return invitations stopped
     */
    int withdraw(UUID campaignId, UUID launchId, Instant now);

    /**
     * Deletes the commands that were published before that instant. A command that was not published yet stays.
     *
     * @return commands deleted
     */
    int purgePublished(Instant publishedBefore);
}
