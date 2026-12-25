package ec.yawar.analytics.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.application.demo.DemoSettings;
import ec.yawar.analytics.interfaces.cli.DemoDataCommand;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The command that generates the fictitious data exists only in the run that asks for it. */
class DemoConfigTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(DemoConfig.class)
            .withBean(DemoDataService.class, () -> mock(DemoDataService.class));

    @Test
    void aNormalStartHasNoCommandSoNothingIsGenerated() {
        context.run(started -> assertThat(started).doesNotHaveBean(DemoDataCommand.class));
        context.withPropertyValues("yawar.analytics.demo.generate=false")
                .run(started -> assertThat(started).doesNotHaveBean(DemoDataCommand.class));
    }

    @Test
    void theRunThatAsksForItHasTheCommand() {
        context.withPropertyValues("yawar.analytics.demo.generate=true")
                .run(started -> assertThat(started).hasSingleBean(DemoDataCommand.class));
    }

    @Test
    void theSeedIsFixedUnlessConfigured() {
        context.run(started -> assertThat(started.getBean(DemoSettings.class).seed()).isEqualTo(20260101L));
        context.withPropertyValues("yawar.analytics.demo.seed=42")
                .run(started -> assertThat(started.getBean(DemoSettings.class).seed()).isEqualTo(42L));
    }
}
