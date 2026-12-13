package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ec.yawar.coldchain.domain.Reading;
import ec.yawar.coldchain.domain.ReadingLimits;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReadingIngestionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
    private final ReadingCodec codec = mock(ReadingCodec.class);
    private final ReadingStream stream = mock(ReadingStream.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ReadingIngestionService service = new ReadingIngestionService(codec,
            new ReadingLimits(-80, 60, Duration.ofMinutes(5), Duration.ofDays(7)), stream,
            Clock.fixed(NOW, ZoneOffset.UTC), new ReadingMetrics(meters));
    private final UUID fridge = UUID.randomUUID();
    private final byte[] payload = "raw".getBytes(StandardCharsets.UTF_8);

    @Test
    void publishesTheCanonicalPayloadKeyedByTheFridge() {
        Reading reading = new Reading(fridge, NOW, 4.0);
        byte[] canonical = "canonical".getBytes(StandardCharsets.UTF_8);
        org.mockito.Mockito.when(codec.decode(fridge, payload)).thenReturn(reading);
        org.mockito.Mockito.when(codec.encode(reading)).thenReturn(canonical);

        service.ingest(new RawReading(fridge, payload));

        ArgumentCaptor<RawReading> published = ArgumentCaptor.forClass(RawReading.class);
        verify(stream).publish(published.capture());
        assertThat(published.getValue().fridgeId()).isEqualTo(fridge);
        assertThat(published.getValue().payload()).isEqualTo(canonical);
    }

    @Test
    void anImplausibleReadingNeverReachesTheStream() {
        org.mockito.Mockito.when(codec.decode(fridge, payload)).thenReturn(new Reading(fridge, NOW, 500));

        assertThatThrownBy(() -> service.ingest(new RawReading(fridge, payload)))
                .isInstanceOfSatisfying(InvalidReadingException.class,
                        e -> assertThat(e.code()).isEqualTo("TEMPERATURE_OUT_OF_RANGE"));
        verify(stream, never()).publish(any());
    }

    @Test
    void aReadingFromTheFutureIsRefused() {
        org.mockito.Mockito.when(codec.decode(fridge, payload))
                .thenReturn(new Reading(fridge, NOW.plus(Duration.ofHours(1)), 4));

        assertThatThrownBy(() -> service.ingest(new RawReading(fridge, payload)))
                .isInstanceOfSatisfying(InvalidReadingException.class,
                        e -> assertThat(e.code()).isEqualTo("TIMESTAMP_IN_FUTURE"));
    }

    @Test
    void aMalformedPayloadStopsAtTheCodec() {
        org.mockito.Mockito.when(codec.decode(fridge, payload))
                .thenThrow(new InvalidReadingException(InvalidReadingException.MALFORMED, "x"));

        assertThatThrownBy(() -> service.ingest(new RawReading(fridge, payload)))
                .isInstanceOf(InvalidReadingException.class);
        verify(stream, never()).publish(any());
    }

    @Test
    void aStreamOutagePropagatesSoTheMessageStaysUnacknowledged() {
        org.mockito.Mockito.when(codec.decode(fridge, payload)).thenReturn(new Reading(fridge, NOW, 4));
        org.mockito.Mockito.when(codec.encode(any())).thenReturn(payload);
        doThrow(new ReadingStreamUnavailableException("down", null)).when(stream).publish(any());

        assertThatThrownBy(() -> service.ingest(new RawReading(fridge, payload)))
                .isInstanceOf(ReadingStreamUnavailableException.class);
    }

    private double lagSeconds() {
        return meters.get("coldchain.ingest.lag.seconds").gauge().value();
    }

    @Test
    void theLagGaugeHasNoValueUntilTheFirstSample() {
        assertThat(lagSeconds()).isNaN();
    }

    @Test
    void theLagGaugeIsHowOldTheReadingWasWhenTaken() {
        org.mockito.Mockito.when(codec.decode(fridge, payload))
                .thenReturn(new Reading(fridge, NOW.minusSeconds(42), 4));
        org.mockito.Mockito.when(codec.encode(any())).thenReturn(payload);

        service.ingest(new RawReading(fridge, payload));

        assertThat(lagSeconds()).isEqualTo(42.0);
    }

    @Test
    void aFutureTimestampIsNotASampleOfTheLag() {
        org.mockito.Mockito.when(codec.decode(fridge, payload))
                .thenReturn(new Reading(fridge, NOW.minusSeconds(7), 4))
                .thenReturn(new Reading(fridge, NOW.plusSeconds(120), 4));
        org.mockito.Mockito.when(codec.encode(any())).thenReturn(payload);

        service.ingest(new RawReading(fridge, payload));
        service.ingest(new RawReading(fridge, payload));

        assertThat(lagSeconds()).isEqualTo(7.0);
    }

    @Test
    void aBackfilledReadingOlderThanAnHourIsNotASampleEither() {
        org.mockito.Mockito.when(codec.decode(fridge, payload))
                .thenReturn(new Reading(fridge, NOW.minusSeconds(5), 4))
                .thenReturn(new Reading(fridge, NOW.minus(Duration.ofHours(3)), 4));
        org.mockito.Mockito.when(codec.encode(any())).thenReturn(payload);

        service.ingest(new RawReading(fridge, payload));
        service.ingest(new RawReading(fridge, payload));

        assertThat(lagSeconds()).isEqualTo(5.0);
    }
}
