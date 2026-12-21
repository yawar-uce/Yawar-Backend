package ec.yawar.coldchain.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.coldchain.application.ExcursionStore.Closed;
import ec.yawar.coldchain.application.ExcursionStore.Exceeded;
import ec.yawar.coldchain.application.ExcursionStore.FridgeState;
import ec.yawar.coldchain.application.ExcursionStore.Window;
import ec.yawar.coldchain.domain.ExcursionRule;
import ec.yawar.coldchain.domain.ExcursionRule.OpenExcursion;
import ec.yawar.coldchain.domain.ExcursionRule.Sample;
import ec.yawar.coldchain.domain.Reading;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ExcursionDetectorTest {

    private static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");
    private final ExcursionStore store = mock(ExcursionStore.class);
    private final ExcursionEvents events = mock(ExcursionEvents.class);
    private final ExcursionRule rule = new ExcursionRule(Duration.ZERO, Duration.ofSeconds(30), Duration.ofMinutes(15),
            Duration.ofMinutes(5), Duration.ofHours(1));
    private final UUID fridge = UUID.randomUUID();
    private final UUID location = UUID.randomUUID();

    private ExcursionDetector detectorAt(Instant now) {
        return new ExcursionDetector(store, events, rule, Clock.fixed(now, ZoneOffset.UTC));
    }

    private ExcursionDetector detector() {
        return detectorAt(T0.plusSeconds(120));
    }

    private FridgeState state(Optional<OpenExcursion> open, Sample... samples) {
        return new FridgeState(fridge, "Red cells 1", location, 2, 6, open, List.of(samples));
    }

    private static Sample s(long seconds, double temperature) {
        return new Sample(T0.plusSeconds(seconds), temperature);
    }

    private void given(FridgeState state) {
        when(store.states(anyCollection())).thenReturn(List.of(state));
    }

    private void afterStored(ExcursionDetector detector) {
        detector.afterStored(List.of(new Reading(fridge, T0.plusSeconds(60), 8.4)));
    }

    @Test
    void theFirstOutOfRangeReadingStartsTheExcursionAndPublishesTheAlertOnce() {
        given(state(Optional.empty(), s(0, 8.0), s(10, 8.2)));
        when(store.open(any(), eq(fridge), eq(T0))).thenReturn(true);

        afterStored(detector());

        ArgumentCaptor<ExcursionEvents.Started> event = ArgumentCaptor.forClass(ExcursionEvents.Started.class);
        verify(events).started(event.capture());
        assertThat(event.getValue().fridgeId()).isEqualTo(fridge);
        assertThat(event.getValue().label()).isEqualTo("Red cells 1");
        assertThat(event.getValue().locationId()).isEqualTo(location);
        assertThat(event.getValue().startedAt()).isEqualTo(T0);
        assertThat(event.getValue().temperature()).isEqualTo(8.0);
        assertThat(event.getValue().rangeMin()).isEqualTo(2);
        assertThat(event.getValue().rangeMax()).isEqualTo(6);
        assertThat(event.getValue().detectedAt()).isEqualTo(T0.plusSeconds(120));
        assertThat(event.getValue().detectedLate()).isFalse();
        assertThat(event.getValue().demo()).as("a registered fridge is real unless it says otherwise").isFalse();
        verify(events, never()).detected(any());
        verify(events, never()).closed(any());
    }

    @Test
    void theThreeEventsOfADemonstrationFridgeSaySo() {
        UUID id = UUID.randomUUID();
        FridgeState opening = new FridgeState(fridge, "Demo 1", location, 2, 6, Optional.empty(),
                List.of(s(0, 8.0), s(10, 8.2)), true);
        given(opening);
        when(store.open(any(), eq(fridge), eq(T0))).thenReturn(true);
        afterStored(detector());
        ArgumentCaptor<ExcursionEvents.Started> started = ArgumentCaptor.forClass(ExcursionEvents.Started.class);
        verify(events).started(started.capture());
        assertThat(started.getValue().demo()).isTrue();

        given(new FridgeState(fridge, "Demo 1", location, 2, 6, Optional.of(new OpenExcursion(T0, false)),
                List.of(s(0, 8.0), s(30, 8.2), s(60, 8.4)), true));
        when(store.markExceeded(fridge, T0.plusSeconds(30))).thenReturn(Optional.of(new Exceeded(id, T0)));
        afterStored(detector());
        ArgumentCaptor<ExcursionEvents.Detected> detected = ArgumentCaptor.forClass(ExcursionEvents.Detected.class);
        verify(events).detected(detected.capture());
        assertThat(detected.getValue().demo()).isTrue();

        given(new FridgeState(fridge, "Demo 1", location, 2, 6, Optional.of(new OpenExcursion(T0, true)),
                List.of(s(60, 8.4), s(70, 4.0)), true));
        when(store.close(fridge, T0.plusSeconds(70))).thenReturn(Optional.of(
                new ec.yawar.coldchain.application.ExcursionStore.Closed(id, T0, T0.plusSeconds(70), true, 8.0, 8.4)));
        afterStored(detector());
        ArgumentCaptor<ExcursionEvents.Closed> closed = ArgumentCaptor.forClass(ExcursionEvents.Closed.class);
        verify(events).closed(closed.capture());
        assertThat(closed.getValue().demo()).isTrue();
    }

    @Test
    void exceedingTheAllowedTimePublishesTemperatureExcursionDetectedOnce() {
        UUID id = UUID.randomUUID();
        given(state(Optional.of(new OpenExcursion(T0, false)), s(0, 8.0), s(30, 8.2), s(60, 8.4)));
        when(store.markExceeded(fridge, T0.plusSeconds(30))).thenReturn(Optional.of(new Exceeded(id, T0)));

        afterStored(detector());

        ArgumentCaptor<ExcursionEvents.Detected> event = ArgumentCaptor.forClass(ExcursionEvents.Detected.class);
        verify(events).detected(event.capture());
        assertThat(event.getValue().excursionId()).isEqualTo(id);
        assertThat(event.getValue().startedAt()).isEqualTo(T0);
        assertThat(event.getValue().exceededAt()).isEqualTo(T0.plusSeconds(30));
        assertThat(event.getValue().allowedSeconds()).isEqualTo(30);
        assertThat(event.getValue().temperature()).isEqualTo(8.2);
        verify(events, never()).started(any());
    }

    @Test
    void aTransitionCausedByAnOldReadingIsPublishedAllTheSameFlaggedLate() {
        given(state(Optional.empty(), s(0, 8.0), s(40, 8.2)));
        when(store.open(any(), eq(fridge), eq(T0))).thenReturn(true);
        when(store.markExceeded(eq(fridge), any())).thenReturn(Optional.of(new Exceeded(UUID.randomUUID(), T0)));

        afterStored(detectorAt(T0.plus(Duration.ofHours(3))));

        ArgumentCaptor<ExcursionEvents.Started> started = ArgumentCaptor.forClass(ExcursionEvents.Started.class);
        ArgumentCaptor<ExcursionEvents.Detected> detected = ArgumentCaptor.forClass(ExcursionEvents.Detected.class);
        verify(events).started(started.capture());
        verify(events).detected(detected.capture());
        assertThat(started.getValue().detectedLate()).isTrue();
        assertThat(detected.getValue().detectedLate()).isTrue();
        assertThat(started.getValue().detectedAt()).isEqualTo(T0.plus(Duration.ofHours(3)));
    }

    @Test
    void whenAnotherTransactionWonNothingIsPublished() {
        given(state(Optional.empty(), s(0, 8.0), s(40, 8.2)));
        when(store.open(any(), any(), any())).thenReturn(false);
        when(store.markExceeded(any(), any())).thenReturn(Optional.empty());

        afterStored(detector());

        verifyNoInteractions(events);
    }

    @Test
    void inRangeReadingsDoNothing() {
        given(state(Optional.empty(), s(0, 4.0), s(10, 4.2)));

        afterStored(detector());

        verify(store, never()).open(any(), any(), any());
        verifyNoInteractions(events);
    }

    @Test
    void comingBackClosesTheOpenExcursionAndPublishesItOnce() {
        UUID id = UUID.randomUUID();
        Instant back = T0.plusSeconds(100);
        given(state(Optional.of(new OpenExcursion(T0, true)), s(0, 8.0), s(40, 8.2), s(100, 4.0)));
        when(store.close(fridge, back)).thenReturn(Optional.of(new Closed(id, T0, back, true, 8.0, 8.2)));

        afterStored(detector());

        ArgumentCaptor<ExcursionEvents.Closed> event = ArgumentCaptor.forClass(ExcursionEvents.Closed.class);
        verify(events).closed(event.capture());
        assertThat(event.getValue().excursionId()).isEqualTo(id);
        assertThat(event.getValue().durationSeconds()).isEqualTo(100);
        assertThat(event.getValue().exceededAllowedTime()).isTrue();
        assertThat(event.getValue().maxTemperature()).isEqualTo(8.2);
        assertThat(event.getValue().minTemperature()).isEqualTo(8.0);
        verify(events, never()).detected(any());
    }

    @Test
    void whenAnotherTransactionClosedItFirstNothingIsPublished() {
        given(state(Optional.of(new OpenExcursion(T0, true)), s(0, 8.0), s(100, 4.0)));
        when(store.close(any(), any())).thenReturn(Optional.empty());

        afterStored(detector());

        verifyNoInteractions(events);
    }

    @Test
    void anExcursionInsideOneBatchIsStartedExceededAndClosedInOrder() {
        UUID id = UUID.randomUUID();
        given(state(Optional.empty(), s(0, 8.0), s(40, 8.2), s(50, 4.0)));
        when(store.open(any(), eq(fridge), eq(T0))).thenReturn(true);
        when(store.markExceeded(fridge, T0.plusSeconds(40))).thenReturn(Optional.of(new Exceeded(id, T0)));
        when(store.close(fridge, T0.plusSeconds(50))).thenReturn(Optional.of(new Closed(id, T0, T0.plusSeconds(50),
                true, 8.0, 8.2)));

        afterStored(detector());

        var order = org.mockito.Mockito.inOrder(events);
        order.verify(events).started(any());
        order.verify(events).detected(any());
        order.verify(events).closed(any());
    }

    @Test
    void theWindowIsBoundedAroundTheNewReadingsOfEachFridgeAndNoReadingsMeansNoWork() {
        given(state(Optional.empty(), s(0, 4.0)));
        ExcursionDetector detector = detector();

        detector.afterStored(List.of(new Reading(fridge, T0.plusSeconds(5), 4.0), new Reading(fridge, T0, 4.0)));
        detector.afterStored(List.of());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<Window>> windows = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(store).states(windows.capture());
        assertThat(windows.getValue()).containsExactly(new Window(fridge, T0.minus(Duration.ofMinutes(5)),
                T0.plusSeconds(5).plus(Duration.ofMinutes(5))));
        verifyNoInteractions(events);
    }
}
