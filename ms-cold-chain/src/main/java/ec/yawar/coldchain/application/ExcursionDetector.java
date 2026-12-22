package ec.yawar.coldchain.application;

import ec.yawar.coldchain.application.ExcursionStore.Closed;
import ec.yawar.coldchain.application.ExcursionStore.Exceeded;
import ec.yawar.coldchain.application.ExcursionStore.FridgeState;
import ec.yawar.coldchain.application.ExcursionStore.Window;
import ec.yawar.coldchain.domain.ExcursionRule;
import ec.yawar.coldchain.domain.ExcursionRule.Close;
import ec.yawar.coldchain.domain.ExcursionRule.Exceed;
import ec.yawar.coldchain.domain.ExcursionRule.Open;
import ec.yawar.coldchain.domain.ExcursionRule.Transition;
import ec.yawar.coldchain.domain.Reading;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Applies the {@link ExcursionRule} to the fridges whose readings were just stored, inside the same transaction. Only
 * readings that were really new trigger a look (a duplicate changes nothing). Concurrency is the database's: opening
 * goes through the partial unique index and exceeding and closing through conditional updates, and an event is written
 * only by the caller that won, so two consumers, a replay or a redelivery produce one row and one outbox message per
 * transition.
 *
 * <p>Nothing is dropped for being old: an excursion found while the ingestion lagged is recorded and published with
 * {@code detectedLate=true} (the reading that caused it was older than {@code late-after} when it was processed). The
 * flag is for whoever <em>alerts</em>; whoever quarantines acts on every event.
 */
@Service
class ExcursionDetector implements ExcursionDetection {

    private static final Logger log = LoggerFactory.getLogger(ExcursionDetector.class);

    private final ExcursionStore store;
    private final ExcursionEvents events;
    private final ExcursionRule rule;
    private final Clock clock;

    ExcursionDetector(ExcursionStore store, ExcursionEvents events, ExcursionRule rule, Clock clock) {
        this.store = store;
        this.events = events;
        this.rule = rule;
        this.clock = clock;
    }

    @Override
    public void afterStored(Collection<Reading> inserted) {
        if (inserted.isEmpty()) {
            return;
        }
        Map<UUID, Instant[]> span = new HashMap<>();
        for (Reading r : inserted) {
            Instant[] oldestNewest = span.computeIfAbsent(r.fridgeId(),
                    id -> new Instant[] {r.measuredAt(), r.measuredAt()});
            if (r.measuredAt().isBefore(oldestNewest[0])) {
                oldestNewest[0] = r.measuredAt();
            }
            if (r.measuredAt().isAfter(oldestNewest[1])) {
                oldestNewest[1] = r.measuredAt();
            }
        }
        List<Window> windows = new ArrayList<>();
        span.forEach((id, s) -> windows.add(new Window(id, rule.windowStart(s[0], s[1]), rule.windowEnd(s[1]))));
        Instant now = clock.instant();
        for (FridgeState state : store.states(windows)) {
            for (Transition transition : rule.evaluate(state.rangeMin(), state.rangeMax(), state.samples(),
                    state.open())) {
                if (transition instanceof Open open) {
                    open(state, open, now);
                } else if (transition instanceof Exceed exceed) {
                    exceed(state, exceed, now);
                } else if (transition instanceof Close close) {
                    close(state, close);
                }
            }
        }
    }

    private void open(FridgeState state, Open open, Instant now) {
        UUID id = UUID.randomUUID();
        if (!store.open(id, state.fridgeId(), open.startedAt())) {
            return;
        }
        boolean late = rule.isLate(open.detectedAt(), now);
        events.started(new ExcursionEvents.Started(id, state.fridgeId(), state.label(), state.locationId(),
                open.startedAt(), open.temperature(), state.rangeMin(), state.rangeMax(), now, late, state.demo()));
        log.info("Excursion {} opened on fridge {}{}", id, state.fridgeId(), late ? " (late)" : "");
    }

    private void exceed(FridgeState state, Exceed exceed, Instant now) {
        Optional<Exceeded> marked = store.markExceeded(state.fridgeId(), exceed.at());
        marked.ifPresent(m -> {
            boolean late = rule.isLate(exceed.at(), now);
            events.detected(new ExcursionEvents.Detected(m.id(), state.fridgeId(), state.label(), state.locationId(),
                    m.startedAt(), exceed.at(), rule.allowedTime().toSeconds(), exceed.temperature(),
                    state.rangeMin(), state.rangeMax(), now, late, state.demo()));
            log.info("Excursion {} of fridge {} exceeded the allowed time{}", m.id(), state.fridgeId(),
                    late ? " (late)" : "");
        });
    }

    private void close(FridgeState state, Close close) {
        Optional<Closed> closed = store.close(state.fridgeId(), close.endedAt());
        closed.ifPresent(c -> {
            events.closed(new ExcursionEvents.Closed(c.id(), state.fridgeId(), state.label(), state.locationId(),
                    c.startedAt(), c.endedAt(), Duration.between(c.startedAt(), c.endedAt()).toSeconds(),
                    c.exceededAllowedTime(), c.minTemperature(), c.maxTemperature(), state.demo()));
            log.info("Excursion {} of fridge {} closed", c.id(), state.fridgeId());
        });
    }
}
