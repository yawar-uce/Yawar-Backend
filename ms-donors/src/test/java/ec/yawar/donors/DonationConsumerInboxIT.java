package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ec.yawar.donors.application.RecordDonationUseCase;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.platform.envelope.Envelope;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The idempotent inbox of the donation consumer, on its own. The effect of a donation is idempotent by itself
 * (GREATEST on the date, and nothing is published when the recomputed eligibility equals the stored one), so a
 * repeated delivery leaves the same rows even if the inbox did not stop it: the tests of the effect cannot tell. These
 * count the calls that reach the use case instead.
 */
class DonationConsumerInboxIT extends AbstractDonationIT {

    @MockitoSpyBean RecordDonationUseCase recordDonation;

    @Test
    void theSameEventDeliveredThreeTimesReachesTheUseCaseOnce() throws Exception {
        Registered donor = donor("MALE");
        Envelope event = donation(donor.id(), eligibility.today());

        deliver(event);
        deliver(event);
        deliver(event);

        verify(recordDonation, times(1)).execute(eq(new DonorId(donor.id())), any(), any());
        assertThat(inboxRows(event.eventId())).isEqualTo(1);
    }

    @Test
    void theSameEventDeliveredAtTheSameTimeReachesTheUseCaseOnce() throws Exception {
        Registered donor = donor("FEMALE");
        Envelope event = donation(donor.id(), eligibility.today());
        Callable<Boolean> delivery = () -> {
            deliver(event);
            return true;
        };

        atOnce(List.of(delivery, delivery, delivery, delivery));

        verify(recordDonation, times(1)).execute(eq(new DonorId(donor.id())), any(), any());
        assertThat(inboxRows(event.eventId())).isEqualTo(1);
    }

    @Test
    void aDifferentEventForTheSameDonationDateIsNotADuplicate() throws Exception {
        Registered donor = donor("MALE");

        deliver(donation(donor.id(), eligibility.today()));
        deliver(donation(donor.id(), eligibility.today()));

        verify(recordDonation, times(2)).execute(eq(new DonorId(donor.id())), any(), any());
    }
}
