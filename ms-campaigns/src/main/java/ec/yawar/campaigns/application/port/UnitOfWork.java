package ec.yawar.campaigns.application.port;

import java.util.function.Supplier;

/** One transaction of the database: everything written inside is stored together, with its messages, or not at all. */
public interface UnitOfWork {

    /**
     * @throws ec.yawar.campaigns.application.ConcurrentChangeException another writer changed the same data; nothing
     *                                                                  was stored
     */
    <T> T run(Supplier<T> work);
}
