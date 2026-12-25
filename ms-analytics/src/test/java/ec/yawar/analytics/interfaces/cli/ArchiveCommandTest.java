package ec.yawar.analytics.interfaces.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.archive.ArchiveException;
import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchivedMonth;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class ArchiveCommandTest {

    private static final YearMonth FEBRUARY = YearMonth.of(2090, 2);

    private final ArchiveService archive = mock(ArchiveService.class);
    private final List<String> steps = new ArrayList<>();

    private ArchiveCommand command(String command, String month) {
        return new ArchiveCommand(archive, command, month, () -> steps.add("stopped"));
    }

    @Test
    void itArchivesTheMonthAndThenStopsTheService() {
        when(archive.archive(FEBRUARY)).thenAnswer(call -> {
            steps.add("archived");
            return new ArchivedMonth(FEBRUARY, "events-2090-02.parquet", 3);
        });

        command("archive", "2090-02").run(new DefaultApplicationArguments());

        assertThat(steps).containsExactly("archived", "stopped");
    }

    @Test
    void itRestoresTheMonthAndThenStopsTheService() {
        when(archive.restore(FEBRUARY)).thenAnswer(call -> {
            steps.add("restored");
            return new ArchivedMonth(FEBRUARY, "events-2090-02.parquet", 3);
        });

        command("restore", "2090-02").run(new DefaultApplicationArguments());

        assertThat(steps).containsExactly("restored", "stopped");
    }

    @Test
    void withoutAMonthOrWithAnotherCommandItDoesNothingAndTheRunFails() {
        for (ArchiveCommand wrong : List.of(command("archive", null), command("restore", "02/2090"),
                command("archive", "2090-13"), command("delete", "2090-02"), command("", "2090-02"))) {
            assertThat(catchThrowableOfType(IllegalArgumentException.class,
                    () -> wrong.run(new DefaultApplicationArguments()))).isNotNull();
        }
        assertThat(steps).isEmpty();
        verifyNoInteractions(archive);
    }

    @Test
    void whenTheMonthCannotBeRestoredTheRunFailsInsteadOfEndingWell() {
        when(archive.restore(any())).thenThrow(
                new ArchiveException(ArchiveException.Reason.NOT_ARCHIVED, "no file", null));

        ArchiveException failed = catchThrowableOfType(ArchiveException.class,
                () -> command("restore", "2090-02").run(new DefaultApplicationArguments()));

        assertThat(failed).isNotNull();
        assertThat(steps).isEmpty();
    }
}
