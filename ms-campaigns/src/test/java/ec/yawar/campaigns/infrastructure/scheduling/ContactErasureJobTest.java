package ec.yawar.campaigns.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.campaigns.application.ContactErasure;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/** The scheduled erasure of old contacts: it runs every time and never lets a failure stop the next run. */
class ContactErasureJobTest {

    private final ContactErasure erasure = mock(ContactErasure.class);
    private final ContactErasureJob job = new ContactErasureJob(erasure);

    @Test
    void eachRunErasesOnce() {
        when(erasure.run()).thenReturn(new ContactErasure.Result(1, 40));

        job.run();
        job.run();

        verify(erasure, times(2)).run();
    }

    @Test
    void aFailureIsLoggedAndTheNextRunTriesAgain() {
        when(erasure.run()).thenThrow(new DataAccessResourceFailureException("down"))
                .thenReturn(new ContactErasure.Result(0, 0));

        assertThatCode(job::run).doesNotThrowAnyException();
        assertThatCode(job::run).doesNotThrowAnyException();

        verify(erasure, times(2)).run();
    }
}
