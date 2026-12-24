package ec.yawar.campaigns.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** What the service does by itself ({@code yawar.campaigns.*}). */
@ConfigurationProperties("yawar.campaigns")
public record CampaignSettings(boolean autoLaunch, int autoLaunchMax, Duration autoDraftWait) {
}
