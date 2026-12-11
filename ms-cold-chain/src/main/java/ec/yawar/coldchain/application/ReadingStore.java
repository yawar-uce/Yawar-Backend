package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Reading;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Outbound port to the time series. */
public interface ReadingStore {

    /**
     * Stores the readings that are not there yet (natural key fridge + time) and returns exactly those, so a
     * redelivered or replayed reading is stored once and reported once.
     */
    List<Reading> insertNew(Collection<Reading> readings);

    /** The ids, among those given, that are registered fridges. */
    Set<UUID> registeredFridges(Collection<UUID> fridgeIds);
}
