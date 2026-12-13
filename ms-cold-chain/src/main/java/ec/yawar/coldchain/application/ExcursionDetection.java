package ec.yawar.coldchain.application;

import ec.yawar.coldchain.domain.Reading;
import java.util.Collection;

/** Inbound port of the processor: look at the fridges that just received new readings. */
public interface ExcursionDetection {

    /** Must run in the transaction that stored {@code inserted}, so rows and outbox commit with the readings. */
    void afterStored(Collection<Reading> inserted);
}
