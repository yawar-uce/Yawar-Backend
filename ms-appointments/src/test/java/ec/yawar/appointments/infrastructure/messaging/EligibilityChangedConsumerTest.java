package ec.yawar.appointments.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/** The handler of the platform consumer: delegates to the projection and counts, nothing else (no database here). */
class EligibilityChangedConsumerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final EligibilityRepository eligibilities = mock(EligibilityRepository.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    // The platform's collaborators are not used by handle(): they are the template's business.
    private final EligibilityChangedConsumer consumer = new EligibilityChangedConsumer(
            new ConsumerSupport(null, null, null, null, null, 5, Duration.ofSeconds(5)), eligibilities, meters);

    private static Envelope event(UUID donor, long version, String payloadTail) {
        return new Envelope(UUID.randomUUID(), "donors.eligibility.changed", donor.toString(), version,
                Instant.parse("2090-01-01T00:00:00Z"), 1, "corr-1", null, null, "ms-donors",
                JSON.readTree("{\"donorId\":\"" + donor + "\"" + payloadTail + "}"));
    }

    private double count(String outcome) {
        return meters.counter("yawar.appointments.eligibility.events", "outcome", outcome).count();
    }

    @Test
    void itReadsTheQueueOfTheTopology() {
        assertThat(consumer.queue()).isEqualTo("appointments.eligibility");
        assertThat(consumer.consumerName()).isEqualTo("appointments.eligibility");
    }

    @Test
    void anEventIsAppliedThroughTheProjectionAndCountedAsApplied() {
        UUID donor = UUID.randomUUID();
        when(eligibilities.upsertIfNewer(any())).thenReturn(true);

        consumer.handle(event(donor, 3, ",\"userId\":\"sub\",\"eligible\":true,\"profileComplete\":true"));

        ArgumentCaptor<Eligibility> row = ArgumentCaptor.forClass(Eligibility.class);
        verify(eligibilities).upsertIfNewer(row.capture());
        assertThat(row.getValue().donorId().value()).isEqualTo(donor);
        assertThat(row.getValue().aggregateVersion()).isEqualTo(3);
        assertThat(count("applied")).isEqualTo(1);
        assertThat(count("stale")).isZero();
    }

    @Test
    void anOlderOrEqualEventIsCountedAsStale() {
        when(eligibilities.upsertIfNewer(any())).thenReturn(false);

        consumer.handle(event(UUID.randomUUID(), 1, ",\"eligible\":true,\"profileComplete\":true"));

        assertThat(count("stale")).isEqualTo(1);
        assertThat(count("applied")).isZero();
    }

    @Test
    void aBrokenPayloadNeverReachesTheProjection() {
        assertThatThrownBy(() -> consumer.handle(event(UUID.randomUUID(), 1, ",\"eligible\":\"yes\"")))
                .isInstanceOf(NonRetryableMessageException.class);

        verifyNoInteractions(eligibilities);
    }

    @Test
    void aDatabaseFailureIsNotSwallowedSoThePlatformRetriesTheMessage() {
        when(eligibilities.upsertIfNewer(any())).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> consumer.handle(
                event(UUID.randomUUID(), 1, ",\"eligible\":true,\"profileComplete\":true")))
                .isInstanceOf(IllegalStateException.class).isNotInstanceOf(NonRetryableMessageException.class);
    }
}
