package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.ConsentPurpose;
import ec.yawar.donors.domain.DonorId;
import java.time.Instant;
import java.util.List;

public interface ConsentRepository {

    void insert(DonorId donorId, Consent consent);

    List<Consent> findByDonor(DonorId donorId);

    /** False when the donor already has an active consent for that purpose, which is left untouched. */
    boolean grantIfAbsent(DonorId donorId, Consent consent);

    /** False when the donor has no active consent for that purpose. */
    boolean revokeActive(DonorId donorId, ConsentPurpose purpose, Instant at);
}
