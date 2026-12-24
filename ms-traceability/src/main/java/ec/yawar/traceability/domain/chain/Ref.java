package ec.yawar.traceability.domain.chain;

import java.util.UUID;

/** Something an event is about: how the events of a chain find each other. */
public record Ref(Kind kind, UUID id) {

    public enum Kind { UNIT, DONATION, RESERVATION, REQUEST, EXCURSION, FRIDGE }
}
