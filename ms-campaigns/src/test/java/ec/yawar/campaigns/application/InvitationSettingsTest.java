package ec.yawar.campaigns.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** {@code yawar.campaigns.invitations.*}: 30 days between invitations, and a secret the service does not start without. */
class InvitationSettingsTest {

    private static final String KEY = "a-secret-of-the-tests-0123456789abcdef";

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(InvitationSettings.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void aDonorIsInvitedAtMostEvery30DaysUnlessAnotherIntervalIsSet() {
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=" + KEY).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(InvitationSettings.class))
                    .isEqualTo(new InvitationSettings(Duration.ofDays(30), KEY));
        });
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=" + KEY,
                "yawar.campaigns.invitations.interval=P45D").run(context -> assertThat(
                context.getBean(InvitationSettings.class).interval()).isEqualTo(Duration.ofDays(45)));
    }

    @Test
    void withoutASecretOfAtLeast32CharactersTheServiceDoesNotStart_andTheErrorDoesNotShowIt() {
        runner.run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=  ")
                .run(context -> assertThat(context).hasFailed());
        String shortKey = KEY.substring(0, 31);
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=" + shortKey).run(context -> {
            assertThat(context).hasFailed();
            Throwable root = context.getStartupFailure();
            while (root.getCause() != null) {
                root = root.getCause();
            }
            assertThat(root).hasMessageContaining("CAMPAIGNS_CONTACT_KEY").hasMessageNotContaining(shortKey);
        });
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=" + KEY.substring(0, 32))
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void anIntervalThatIsNotPositiveStopsTheService() {
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=" + KEY,
                "yawar.campaigns.invitations.interval=PT0S").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("yawar.campaigns.invitations.contact-key=" + KEY,
                "yawar.campaigns.invitations.interval=-P1D").run(context -> assertThat(context).hasFailed());
    }
}
