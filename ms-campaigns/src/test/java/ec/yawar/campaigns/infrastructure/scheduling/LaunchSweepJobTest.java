package ec.yawar.campaigns.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.campaigns.application.LaunchSweep;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/** The scheduled sweep: it runs every time and never lets a failure stop the next run. */
class LaunchSweepJobTest {

    private final LaunchSweep sweep = mock(LaunchSweep.class);
    private final LaunchSweepJob job = new LaunchSweepJob(sweep);

    @Test
    void eachRunSweepsOnce() {
        when(sweep.sweep()).thenReturn(new LaunchSweep.Result(1, 3));

        job.run();
        job.run();

        verify(sweep, times(2)).sweep();
    }

    @Test
    void aFailureIsLoggedAndTheNextRunTriesAgain() {
        when(sweep.sweep()).thenThrow(new DataAccessResourceFailureException("down"))
                .thenReturn(new LaunchSweep.Result(0, 0));

        assertThatCode(job::run).doesNotThrowAnyException();
        assertThatCode(job::run).doesNotThrowAnyException();

        verify(sweep, times(2)).sweep();
    }
}
