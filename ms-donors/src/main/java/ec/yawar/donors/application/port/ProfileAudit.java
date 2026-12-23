package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.ProfileChange;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.List;

/** Audit trail of the donor profile (RNF-03). */
public interface ProfileAudit {

    /** Records who changed which fields and when, with their previous values. */
    void record(DonorId donor, UserId actor, List<ProfileChange> changes, Instant at);

    /** The trail of a donor, oldest first. */
    List<Entry> findByDonor(DonorId donor);

    record Entry(UserId actor, ProfileChange change, Instant at) {
    }
}
