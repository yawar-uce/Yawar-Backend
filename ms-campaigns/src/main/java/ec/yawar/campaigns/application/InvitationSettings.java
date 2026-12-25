package ec.yawar.campaigns.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** How donors are invited ({@code yawar.campaigns.invitations.*}). */
@ConfigurationProperties("yawar.campaigns.invitations")
public record InvitationSettings(Duration interval, String contactKey) {
}
