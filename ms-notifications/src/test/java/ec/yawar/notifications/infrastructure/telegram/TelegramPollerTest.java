package ec.yawar.notifications.infrastructure.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.notifications.infrastructure.scheduling.AdvisoryLock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TelegramPollerTest {

    /** The reader starts in another thread: whichever is faster, it must not take itself for a stopped one. */
    @Test
    void everyStartReads() throws Exception {
        Semaphore turns = new Semaphore(0);
        AdvisoryLock lock = mock(AdvisoryLock.class);
        when(lock.runExclusively(anyString(), any())).thenAnswer(call -> {
            turns.release();
            return Optional.empty();
        });
        TelegramPoller poller = new TelegramPoller(null, new TelegramProperties("token", "bot", "", Duration.ZERO,
                Duration.ofMinutes(1)), null, null, lock, null);

        for (int i = 1; i <= 2000; i++) {
            poller.start();
            assertThat(turns.tryAcquire(2, TimeUnit.SECONDS)).as("start number %d reads", i).isTrue();
            poller.stop();
        }
    }
}
