package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.ConsentPurpose;
import ec.yawar.donors.domain.DonorId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ConsentRepository {

    void insert(DonorId donorId, Consent consent);

    List<Consent> findByDonor(DonorId donorId);

    /**
     * False when the donor already has an active consent for that purpose, which is left untouched. The consent
     * passed must be active. Lock the donor first ({@link DonorRepository#lockForChange}).
     */
    boolean grantIfAbsent(DonorId donorId, Consent consent);

    /**
     * Returns the stored revocation date, which is never earlier than the grant (clocks of replicas differ); empty
     * when the donor has no active consent for that purpose. Lock the donor first
     * ({@link DonorRepository#lockForChange}).
     */
    Optional<Instant> revokeActive(DonorId donorId, ConsentPurpose purpose, Instant at);
}
