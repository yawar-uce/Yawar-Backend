package ec.yawar.analytics.application.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.domain.event.IncomingEvent;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventIngestionTest {

    private static final String DONOR = "5b0c2a0e-9d0f-4d5e-8a55-0d7f3c1e9a11";
    private static final Instant AT = Instant.parse("2090-03-04T15:00:00Z");

    private final FakeStore store = new FakeStore();
    private final EventIngestion ingestion = new EventIngestion(store);

    @Test
    void theWholeBatchGoesToTheStoreInOneWriteAndInItsOrder() {
        List<IncomingEvent> batch = List.of(unit("u-1"), unit("u-2"), unit("u-3"));

        List<IncomingEvent> never = ingestion.ingest(batch);

        assertThat(never).isEmpty();
        assertThat(store.writes).hasSize(1);
        assertThat(store.writes.get(0)).extracting(StoredEvent::eventId)
                .containsExactlyElementsOf(batch.stream().map(IncomingEvent::eventId).toList());
    }

    @Test
    void whatReachesTheStoreIsOnlyWhatIsAllowed() {
        IncomingEvent booked = event("appointments.appointment.booked", "a-1", AT,
                Map.of("appointmentId", "a-1", "donorId", DONOR, "pointId", "p-1", "pointName", "Cruz Roja"));
        IncomingEvent consent = event("donors.consent.granted", DONOR, AT, Map.of("donorId", DONOR, "purpose", "CAMPAIGNS"));
        IncomingEvent unknown = event("inventory.unit.teleported", "u-9", AT, Map.of("donorId", DONOR));

        ingestion.ingest(List.of(booked, consent, unknown));

        assertThat(store.stored).hasSize(3);
        assertThat(store.stored.get(0).payload()).containsOnlyKeys("appointmentId", "pointId");
        assertThat(store.stored.get(1).aggregateId()).isEmpty();
        assertThat(store.stored.get(1).payload()).containsOnlyKeys("purpose");
        assertThat(store.stored.get(2).known()).isFalse();
        assertThat(store.stored.toString()).doesNotContain(DONOR);
    }

    @Test
    void anEmptyBatchDoesNotTouchTheStore() {
        assertThat(ingestion.ingest(List.of())).isEmpty();
        assertThat(store.writes).isEmpty();
    }

    @Test
    void anEventTheStoreRefusesIsGivenBackAloneAndTheOthersAreStored() {
        IncomingEvent first = unit("u-1");
        IncomingEvent wrong = unit("u-2");
        IncomingEvent last = unit("u-3");
        store.refused.add(wrong.eventId());

        List<IncomingEvent> never = ingestion.ingest(List.of(first, wrong, last));

        assertThat(never).containsExactly(wrong);
        assertThat(store.stored).extracting(StoredEvent::eventId).containsExactly(first.eventId(), last.eventId());
        assertThat(store.writes).as("the batch, then one by one").hasSize(4);
    }

    @Test
    void aBatchOfOneRefusedEventGivesItBack() {
        IncomingEvent wrong = unit("u-1");
        store.refused.add(wrong.eventId());

        assertThat(ingestion.ingest(List.of(wrong))).containsExactly(wrong);
        assertThat(store.stored).isEmpty();
    }

    @Test
    void anEventDatedOutsideTheHistoryIsGivenBackWithoutReachingTheStore() {
        IncomingEvent good = unit("u-1");
        IncomingEvent fromTheFuture = event("inventory.unit.expired", "u-2", Instant.parse("2500-01-01T00:00:00Z"), Map.of());

        List<IncomingEvent> never = ingestion.ingest(List.of(fromTheFuture, good));

        assertThat(never).containsExactly(fromTheFuture);
        assertThat(store.stored).extracting(StoredEvent::eventId).containsExactly(good.eventId());
        assertThat(store.writes).hasSize(1);
    }

    @Test
    void whenTheStoreIsNotAvailableNothingIsGivenBackAndTheCallerKnows() {
        store.down = true;

        assertThatThrownBy(() -> ingestion.ingest(List.of(unit("u-1"), unit("u-2"))))
                .isInstanceOf(StoreUnavailableException.class);
        assertThat(store.stored).isEmpty();
    }

    @Test
    void whenTheStoreGoesAwayWhileLookingForTheRefusedEventTheCallerKnows() {
        IncomingEvent first = unit("u-1");
        IncomingEvent wrong = unit("u-2");
        store.refused.add(wrong.eventId());
        store.downAfterWrites = 2;

        assertThatThrownBy(() -> ingestion.ingest(List.of(first, wrong, unit("u-3"))))
                .isInstanceOf(StoreUnavailableException.class);
        assertThat(store.stored).extracting(StoredEvent::eventId).containsExactly(first.eventId());
    }

    private static IncomingEvent unit(String unitId) {
        return event("inventory.unit.expired", unitId, AT, Map.of("unitId", unitId));
    }

    private static IncomingEvent event(String type, String aggregateId, Instant at, Map<String, Object> payload) {
        return new IncomingEvent(UUID.randomUUID(), type, "ms-test", aggregateId, 1, at, 1, "corr-1", payload);
    }

    /** A store that refuses the batches with one of the refused events, and can go away. */
    private static final class FakeStore implements EventStore {

        final List<List<StoredEvent>> writes = new ArrayList<>();
        final List<StoredEvent> stored = new ArrayList<>();
        final Set<UUID> refused = new HashSet<>();
        boolean down;
        int downAfterWrites = Integer.MAX_VALUE;

        @Override
        public void store(List<StoredEvent> events) {
            if (down || writes.size() >= downAfterWrites) {
                throw new StoreUnavailableException("gone", null);
            }
            writes.add(List.copyOf(events));
            if (events.stream().anyMatch(event -> refused.contains(event.eventId()))) {
                throw new StoreRejectedException("refused", null);
            }
            stored.addAll(events);
        }
    }
}
