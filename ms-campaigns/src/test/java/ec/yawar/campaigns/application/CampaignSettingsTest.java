package ec.yawar.campaigns.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** {@code yawar.campaigns.*}: nothing is launched alone unless somebody turns it on. */
class CampaignSettingsTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CampaignSettings.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void byDefaultNothingIsLaunchedAlone_theLimitIs200_andTheWaitSevenDays() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CampaignSettings.class))
                    .isEqualTo(new CampaignSettings(false, 200, Duration.ofDays(7)));
        });
    }

    @Test
    void theThreeValuesAreRead() {
        runner.withPropertyValues("yawar.campaigns.auto-launch=true", "yawar.campaigns.auto-launch-max=50",
                "yawar.campaigns.auto-draft-wait=P2D").run(context -> assertThat(
                context.getBean(CampaignSettings.class)).isEqualTo(new CampaignSettings(true, 50, Duration.ofDays(2))));
    }

    @Test
    void aLimitBelowOneOrANegativeWaitStopsTheService() {
        runner.withPropertyValues("yawar.campaigns.auto-launch-max=0").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("yawar.campaigns.auto-draft-wait=-PT1S")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("yawar.campaigns.auto-launch-max=1", "yawar.campaigns.auto-draft-wait=PT0S")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
