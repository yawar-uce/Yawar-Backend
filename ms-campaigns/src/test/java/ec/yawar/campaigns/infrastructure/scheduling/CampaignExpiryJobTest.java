package ec.yawar.campaigns.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.campaigns.application.CampaignExpiry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/** The scheduled run: it closes what expired and never lets a failure stop the next run. */
class CampaignExpiryJobTest {

    private final CampaignExpiry expiry = mock(CampaignExpiry.class);
    private final CampaignExpiryJob job = new CampaignExpiryJob(expiry);

    @Test
    void eachRunClosesWhatExpired() {
        when(expiry.closeExpired()).thenReturn(2);

        job.run();
        job.run();

        verify(expiry, times(2)).closeExpired();
    }

    @Test
    void aFailureIsLoggedAndTheNextRunTriesAgain() {
        when(expiry.closeExpired()).thenThrow(new DataAccessResourceFailureException("down")).thenReturn(1);

        assertThatCode(job::run).doesNotThrowAnyException();
        assertThatCode(job::run).doesNotThrowAnyException();

        verify(expiry, times(2)).closeExpired();
    }
}
