package ec.yawar.donors.application;

import ec.yawar.donors.application.port.BloodTypeCorrections;
import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.ProfileChange;
import ec.yawar.donors.domain.UserId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Everything ms-donors holds about the caller, for them to download (HU-05, LOPDP right of access, ADR-047). The
 * profile is found by the token's subject only, and the identity of the staff who changed it stays behind: the result
 * says only whether the donor or staff did it. The date of the last donation and the date from which the donor may
 * donate again are part of it, since the donation history is fed from ms-appointments (ADR-052). Reading one's own
 * data is not audited (RF-51 covers staff reads).
 */
@Service
public class ExportMyDataUseCase {

    private final DonorRepository donors;
    private final ConsentRepository consents;
    private final ProfileAudit audit;
    private final BloodTypeCorrections corrections;
    private final Clock clock;
    private final EligibilityService eligibility;

    public ExportMyDataUseCase(DonorRepository donors, ConsentRepository consents, ProfileAudit audit,
                               BloodTypeCorrections corrections, Clock clock, EligibilityService eligibility) {
        this.donors = donors;
        this.consents = consents;
        this.audit = audit;
        this.corrections = corrections;
        this.clock = clock;
        this.eligibility = eligibility;
    }

    /** One snapshot for all the reads, so a change made meanwhile does not appear in only part of the file. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DataExport execute(UserId userId) {
        Donor donor = donors.findByUserId(userId).orElseThrow(DonorNotFoundException::new);
        List<Change> changes = audit.findByDonor(donor.id()).stream()
                .map(e -> new Change(e.change(), e.actor().equals(userId) ? ChangedBy.SELF : ChangedBy.STAFF, e.at()))
                .toList();
        return new DataExport(donor, donors.bloodTypeConfirmedAt(donor.id()).orElse(null),
                consents.findByDonor(donor.id()), changes, corrections.findByDonor(donor.id()),
                eligibility.lastDonationDate(donor.id()).orElse(null), eligibility.nextEligibleDate(donor.id()),
                clock.instant());
    }

    public enum ChangedBy {
        SELF,
        STAFF
    }

    public record Change(ProfileChange change, ChangedBy changedBy, Instant at) {
    }

    /** @param lastDonationDate null if no donation was recorded; nextEligibleDate null unless a deferral is running */
    public record DataExport(Donor donor, Instant bloodTypeConfirmedAt, List<Consent> consents, List<Change> changes,
                             List<BloodTypeCorrections.Request> corrections, LocalDate lastDonationDate,
                             LocalDate nextEligibleDate, Instant exportedAt) {
    }
}
