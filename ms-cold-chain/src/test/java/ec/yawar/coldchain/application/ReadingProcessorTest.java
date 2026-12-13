package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.coldchain.domain.Reading;
import ec.yawar.coldchain.domain.ReadingLimits;
import ec.yawar.coldchain.domain.UnknownFridgePolicy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReadingProcessorTest {

    private static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");
    private final ReadingCodec codec = mock(ReadingCodec.class);
    private final ReadingStore store = mock(ReadingStore.class);
    private final ExcursionDetection detection = mock(ExcursionDetection.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ReadingLimits limits = new ReadingLimits(-80, 60, Duration.ofMinutes(5), Duration.ofDays(7));
    private final UUID known = UUID.randomUUID();
    private final UUID unknown = UUID.randomUUID();

    private ReadingProcessor processor(UnknownFridgePolicy policy) {
        return new ReadingProcessor(codec, limits, store, policy, new ReadingMetrics(meters), detection,
                java.time.Clock.fixed(T0.plusSeconds(60), java.time.ZoneOffset.UTC));
    }

    private RawReading raw(UUID fridge, String tag) {
        return new RawReading(fridge, tag.getBytes());
    }

    private double count(String name) {
        return meters.get(name).counter().count();
    }

    @SuppressWarnings("unchecked")
    private Collection<Reading> inserted() {
        ArgumentCaptor<Collection<Reading>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(store).insertNew(captor.capture());
        return captor.getValue();
    }

    @Test
    void storesTheBatchAndCountsDuplicatesAbsorbedByTheKey() {
        Reading a = new Reading(known, T0, 4);
        Reading b = new Reading(known, T0.plusSeconds(10), 4.1);
        when(codec.decode(known, "a".getBytes())).thenReturn(a);
        when(codec.decode(known, "b".getBytes())).thenReturn(b);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenReturn(List.of(b));

        processor(UnknownFridgePolicy.STORE).process(List.of(raw(known, "a"), raw(known, "b")));

        assertThat(inserted()).containsExactly(a, b);
        assertThat(count("coldchain.readings.stored")).isEqualTo(1);
        assertThat(count("coldchain.readings.duplicates")).isEqualTo(1);
    }

    @Test
    void onlyTheReadingsThatWereNewGoToTheExcursionDetection() {
        Reading a = new Reading(known, T0, 4.0);
        Reading b = new Reading(known, T0.plusSeconds(1), 9.0);
        when(codec.decode(any(), any())).thenReturn(a, b);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenReturn(List.of(b));

        processor(UnknownFridgePolicy.STORE).process(List.of(raw(known, "a"), raw(known, "b")));

        verify(detection).afterStored(List.of(b));
    }

    @Test
    void aFailureOfTheDetectionPropagatesSoTheReadingsRollBackWithIt() {
        Reading a = new Reading(known, T0, 4.0);
        when(codec.decode(any(), any())).thenReturn(a);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenReturn(List.of(a));
        org.mockito.Mockito.doThrow(new IllegalStateException("outbox down")).when(detection).afterStored(any());

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> processor(UnknownFridgePolicy.STORE).process(List.of(raw(known, "a"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anUnregisteredFridgeIsStoredAndCountedByDefault() {
        Reading r = new Reading(unknown, T0, 4);
        when(codec.decode(unknown, "u".getBytes())).thenReturn(r);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of());
        when(store.insertNew(anyCollection())).thenReturn(List.of(r));

        processor(UnknownFridgePolicy.STORE).process(List.of(raw(unknown, "u")));

        assertThat(inserted()).containsExactly(r);
        assertThat(count("coldchain.readings.unknown_fridge")).isEqualTo(1);
    }

    @Test
    void anUnregisteredFridgeIsDroppedAndCountedWhenThePolicyIsDrop() {
        Reading k = new Reading(known, T0, 4);
        Reading u = new Reading(unknown, T0, 4);
        when(codec.decode(known, "k".getBytes())).thenReturn(k);
        when(codec.decode(unknown, "u".getBytes())).thenReturn(u);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenReturn(List.of(k));

        processor(UnknownFridgePolicy.DROP).process(List.of(raw(known, "k"), raw(unknown, "u")));

        assertThat(inserted()).containsExactly(k);
        assertThat(count("coldchain.readings.unknown_fridge")).isEqualTo(1);
    }

    @Test
    void invalidRecordsAreCountedAndSkippedWithoutBlockingTheBatch() {
        Reading ok = new Reading(known, T0, 4);
        when(codec.decode(known, "bad".getBytes()))
                .thenThrow(new InvalidReadingException(InvalidReadingException.MALFORMED, "x"));
        when(codec.decode(known, "hot".getBytes())).thenReturn(new Reading(known, T0, 900));
        when(codec.decode(known, "ok".getBytes())).thenReturn(ok);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenReturn(List.of(ok));

        processor(UnknownFridgePolicy.STORE).process(List.of(raw(known, "bad"), raw(known, "hot"), raw(known, "ok")));

        assertThat(inserted()).containsExactly(ok);
        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "MALFORMED_PAYLOAD").counter().count())
                .isEqualTo(1);
        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "TEMPERATURE_OUT_OF_RANGE").counter()
                .count()).isEqualTo(1);
    }

    @Test
    void aBatchOfOnlyInvalidRecordsTouchesNoTable() {
        when(codec.decode(known, "bad".getBytes()))
                .thenThrow(new InvalidReadingException(InvalidReadingException.MALFORMED, "x"));

        processor(UnknownFridgePolicy.STORE).process(List.of(raw(known, "bad")));

        verify(store, never()).insertNew(any());
    }

    @Test
    void aStoreFailurePropagatesSoTheOffsetsAreNotCommitted() {
        when(codec.decode(known, "a".getBytes())).thenReturn(new Reading(known, T0, 4));
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenThrow(new IllegalStateException("database down"));

        assertThatThrownBy(() -> processor(UnknownFridgePolicy.STORE).process(List.of(raw(known, "a"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void implausibleTimestampsWrittenToTheTopicAreSkippedAndCounted() {
        Reading future = new Reading(known, T0.plus(Duration.ofDays(400)), 4);
        Reading ancient = new Reading(known, T0.minus(Duration.ofDays(400)), 4);
        Reading replay = new Reading(known, T0.minus(Duration.ofDays(6)), 4);
        when(codec.decode(known, "future".getBytes())).thenReturn(future);
        when(codec.decode(known, "ancient".getBytes())).thenReturn(ancient);
        when(codec.decode(known, "replay".getBytes())).thenReturn(replay);
        when(store.registeredFridges(anyCollection())).thenReturn(Set.of(known));
        when(store.insertNew(anyCollection())).thenReturn(List.of(replay));

        processor(UnknownFridgePolicy.STORE)
                .process(List.of(raw(known, "future"), raw(known, "ancient"), raw(known, "replay")));

        assertThat(inserted()).containsExactly(replay);
        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "TIMESTAMP_IN_FUTURE").counter().count())
                .isEqualTo(1);
        assertThat(meters.get("coldchain.readings.rejected").tag("reason", "TIMESTAMP_TOO_OLD").counter().count())
                .isEqualTo(1);
    }
}
