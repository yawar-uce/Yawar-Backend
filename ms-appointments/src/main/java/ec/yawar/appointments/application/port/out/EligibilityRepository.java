package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import java.util.Optional;

/** The local projection of ms-donors' eligibility. Written only by the event consumer (C-05). */
public interface EligibilityRepository {

    /**
     * Inserts the row, or replaces the stored one only when {@code incoming.aggregateVersion()} is strictly greater
     * (redelivered and out-of-order events are harmless). When the Keycloak subject of an applied event is stored on
     * another donor, that other row loses its {@code userId} in the same transaction (the subject moved), so the
     * unique subject never fails the event into the dead-letter queue. An ignored (older or equal) event changes
     * nothing, so it cannot take a subject away. An event without a subject (the donor was anonymized) leaves the
     * donor's row without one: nobody can book as that donor any more, and no other row is touched.
     *
     * @return true when the row was inserted or replaced, false when the event was older or equal and ignored
     */
    boolean upsertIfNewer(Eligibility incoming);

    /** The caller's row, by Keycloak subject. */
    Optional<Eligibility> findByUserId(String userId);

    Optional<Eligibility> findByDonorId(DonorId donorId);
}
