package ec.yawar.traceability.interfaces.rest;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

/** What the caller may read of a donor: the widest of its roles counts. */
record Reader(boolean seesTheDonor) {

    private static final Set<String> SEE_THE_DONOR = Set.of("ROLE_auditor", "ROLE_administrator");

    static Reader of(Authentication caller) {
        return new Reader(caller.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .anyMatch(SEE_THE_DONOR::contains));
    }

    /**
     * The member {@code donorId}: null, which leaves it out of the answer, for who may not see it; empty, which is
     * written as null, when the donor is not known.
     */
    @SuppressWarnings("OptionalAssignedToNull")
    Optional<UUID> donor(UUID donorId) {
        return seesTheDonor ? Optional.ofNullable(donorId) : null;
    }
}
