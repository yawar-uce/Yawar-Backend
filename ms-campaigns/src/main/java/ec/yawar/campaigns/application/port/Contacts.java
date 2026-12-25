package ec.yawar.campaigns.application.port;

import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;

/**
 * Who was invited lately, by donor key: the rule "one invitation per donor every 30 days" lives here, held by the
 * database and not by a read before the write.
 */
public interface Contacts {

    /**
     * Reserves each donor for one launch until {@code freeAt}. A donor another launch holds is not reserved; one this
     * launch already holds is reserved again (a page delivered twice). Each reservation is atomic and is kept even when
     * the transaction of the caller fails: the page that comes back finds it.
     *
     * @return the keys this launch holds, among the ones asked
     */
    Set<String> reserve(Collection<String> donorKeys, UUID launchId, Instant now, Instant freeAt);

    /**
     * The invitation of that launch went out at {@code at}: the donor waits until {@code freeAt}, also when the
     * launch had let go of them. A donor another launch holds meanwhile is left as that launch has them.
     */
    void invited(String donorKey, UUID launchId, Instant at, Instant freeAt);

    /** The invitation of that launch did not go out: the donor is free at once, unless another launch holds them. */
    void release(String donorKey, UUID launchId);

    /** Drops the donors who are free at that instant. The database does it by itself; this makes sure. */
    void dropFree(Instant now);

    /** Erases what is kept of a donor here. */
    void forget(String donorKey);
}
