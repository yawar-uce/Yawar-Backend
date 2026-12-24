package ec.yawar.traceability.application.chain;

import ec.yawar.traceability.domain.chain.ChainEvent;
import ec.yawar.traceability.domain.chain.Ref;
import ec.yawar.traceability.domain.chain.UnitChain;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Port to the projection of the chains and to the events of the ledger it is built from. */
public interface ChainStore {

    /** Rows of the ledger in order, from {@code position} on. */
    List<ChainEvent> eventsFrom(long position, int limit);

    /** The events that are about any of the refs. */
    List<ChainEvent> eventsAbout(Set<Ref> refs);

    /** Remembers what the events are about, in place of what was remembered of them before. */
    void index(List<ChainEvent> events);

    /** The units whose chain is tied to any of the refs. */
    Set<UUID> unitsTiedTo(Set<Ref> refs);

    void save(Collection<UnitChain> chains);

    /** Units that some event names, in order, after {@code previous} (null: from the first one). */
    List<UUID> knownUnitsAfter(UUID previous, int limit);

    /** Forgets the units that no event names. */
    void forgetUnknownUnits();

    int version();

    void setVersion(int version);
}
