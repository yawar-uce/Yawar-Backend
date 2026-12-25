package ec.yawar.analytics.interfaces.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class DemoDataCommandTest {

    private final DemoDataService demoData = mock(DemoDataService.class);
    private final List<String> steps = new ArrayList<>();

    @Test
    void itGeneratesTheDataAndThenStopsTheService() {
        when(demoData.generate()).thenAnswer(call -> {
            steps.add("generated");
            return 4992;
        });

        new DemoDataCommand(demoData, () -> steps.add("stopped")).run(new DefaultApplicationArguments());

        assertThat(steps).containsExactly("generated", "stopped");
    }

    @Test
    void whenTheDataCannotBeWrittenTheRunFailsInsteadOfEndingWell() {
        when(demoData.generate()).thenThrow(new AnalyticsUnavailableException("down", null));
        DemoDataCommand command = new DemoDataCommand(demoData, () -> steps.add("stopped"));

        assertThatThrownBy(() -> command.run(new DefaultApplicationArguments()))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(steps).isEmpty();
    }
}
