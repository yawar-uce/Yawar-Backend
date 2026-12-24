package ec.yawar.traceability.application.chain;

import ec.yawar.traceability.application.ledger.LedgerStore;
import ec.yawar.traceability.domain.chain.ChainEvent;
import ec.yawar.traceability.domain.chain.Ref;
import ec.yawar.traceability.domain.chain.UnitChain;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the chains up to date with the ledger and reads one of them in full. Whoever writes a chain holds the head of
 * the ledger, so a chain is never written from a set of events that has just become old.
 */
@Service
public class UnitChains {

    private final ChainStore store;
    private final LedgerStore ledger;

    UnitChains(ChainStore store, LedgerStore ledger) {
        this.store = store;
        this.ledger = ledger;
    }

    /** Brings the chains that the row at {@code position} changes up to date, in the transaction that wrote it. */
    @Transactional
    public void follow(long position) {
        ledger.lockHead();
        List<ChainEvent> events = store.eventsFrom(position, 1);
        store.index(events);
        Set<Ref> refs = events.stream().flatMap(e -> e.refs().stream()).collect(Collectors.toSet());
        Set<UUID> units = store.unitsTiedTo(refs);
        refs.stream().filter(ref -> ref.kind() == Ref.Kind.UNIT).forEach(ref -> units.add(ref.id()));
        store.save(build(units));
    }

    /** The whole chain, with the excursions of its fridges. Empty when no event names the unit. */
    @Transactional(readOnly = true)
    public Optional<UnitChain> find(UUID unit) {
        Map<UUID, ChainEvent> events = new TreeMap<>();
        UnitChain chain = collect(Set.of(unit), events).iterator().next();
        if (events.isEmpty()) {
            return Optional.empty();
        }
        add(events, chain.fridges());
        return Optional.of(UnitChain.of(unit, events.values()));
    }

    /** One batch of the index of the ledger. @return the last position read, or empty at the end */
    @Transactional
    public Optional<Long> reindexAfter(long position, int batch) {
        ledger.lockHead();
        List<ChainEvent> events = store.eventsFrom(position + 1, batch);
        store.index(events);
        return events.isEmpty() ? Optional.empty() : Optional.of(events.getLast().position());
    }

    /** One batch of units, built again. @return the last unit, or empty at the end */
    @Transactional
    public Optional<UUID> rebuildAfter(UUID previous, int batch) {
        ledger.lockHead();
        List<UUID> units = store.knownUnitsAfter(previous, batch);
        store.save(build(units));
        return units.isEmpty() ? Optional.empty() : Optional.of(units.getLast());
    }

    private Collection<UnitChain> build(Collection<UUID> units) {
        return units.isEmpty() ? List.of() : collect(units, new TreeMap<>());
    }

    /** Starts with the events that name the units and follows the links of each chain until nothing new appears. */
    private Collection<UnitChain> collect(Collection<UUID> units, Map<UUID, ChainEvent> events) {
        Set<Ref> read = units.stream().map(id -> new Ref(Ref.Kind.UNIT, id)).collect(Collectors.toSet());
        Set<Ref> next = Set.copyOf(read);
        while (true) {
            add(events, next);
            List<UnitChain> chains = units.stream().map(id -> UnitChain.of(id, events.values())).toList();
            next = chains.stream().flatMap(c -> c.links().stream()).collect(Collectors.toCollection(HashSet::new));
            next.removeAll(read);
            if (next.isEmpty()) {
                return chains;
            }
            read.addAll(next);
        }
    }

    private void add(Map<UUID, ChainEvent> events, Set<Ref> refs) {
        events.putAll(store.eventsAbout(refs).stream()
                .collect(Collectors.toMap(ChainEvent::eventId, Function.identity())));
    }
}
