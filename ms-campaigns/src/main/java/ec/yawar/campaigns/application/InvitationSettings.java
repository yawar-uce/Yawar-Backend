package ec.yawar.campaigns.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How donors are invited ({@code yawar.campaigns.invitations.*}).
 *
 * @param interval   the least time between two invitations to the same donor, whatever the campaign
 * @param contactKey the secret the donor ids are hashed with ({@code CAMPAIGNS_CONTACT_KEY}); only this service has it,
 *                   and with another one the donors invited before are not recognized
 */
@ConfigurationProperties("yawar.campaigns.invitations")
public record InvitationSettings(@DefaultValue("P30D") Duration interval, String contactKey) {

    static final int SHORTEST_KEY = 32;

    public InvitationSettings {
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("yawar.campaigns.invitations.interval must be positive");
        }
        if (contactKey == null || contactKey.isBlank() || contactKey.length() < SHORTEST_KEY) {
            // The text never shows what was configured.
            throw new IllegalArgumentException("yawar.campaigns.invitations.contact-key (CAMPAIGNS_CONTACT_KEY) is "
                    + "required and needs at least " + SHORTEST_KEY + " characters");
        }
    }

    /** Without the secret: a record prints its members. */
    @Override
    public String toString() {
        return "InvitationSettings[interval=" + interval + ", contactKey=***]";
    }
}
