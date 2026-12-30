package ec.yawar.campaigns.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What the service does by itself ({@code yawar.campaigns.*}).
 *
 * @param autoLaunch    launch an automatic campaign when its number arrives; false unless somebody turns it on
 * @param autoLaunchMax the most donors a campaign may have to be launched alone; a larger one waits for a person
 * @param autoDraftWait how long after a campaign of a blood type and point ended an alert may create the next draft
 */
@ConfigurationProperties("yawar.campaigns")
public record CampaignSettings(@DefaultValue("false") boolean autoLaunch,
                               @DefaultValue("200") int autoLaunchMax,
                               @DefaultValue("P7D") Duration autoDraftWait) {

    public CampaignSettings {
        if (autoLaunchMax < 1) {
            throw new IllegalArgumentException("yawar.campaigns.auto-launch-max must be 1 or more");
        }
        if (autoDraftWait == null || autoDraftWait.isNegative()) {
            throw new IllegalArgumentException("yawar.campaigns.auto-draft-wait must not be negative");
        }
    }
}
