package ec.yawar.donors.application;

import ec.yawar.donors.application.port.BloodTypeCorrections;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.ProfileChange;
import ec.yawar.donors.domain.UserId;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recruitment staff confirm or correct the blood type of a donor (RN-10, RF-10). Audited with who did it, when and the
 * previous value (RNF-03).
 */
@Service
public class ConfirmBloodTypeUseCase {

    private final DonorRepository donors;
    private final ProfileAudit audit;
    private final Clock clock;
    private final BloodTypeCorrections corrections;

    public ConfirmBloodTypeUseCase(DonorRepository donors, ProfileAudit audit, Clock clock,
                                   BloodTypeCorrections corrections) {
        this.donors = donors;
        this.audit = audit;
        this.clock = clock;
        this.corrections = corrections;
    }

    @Transactional
    public void execute(DonorId donor, BloodType type, UserId staff) {
        Donor before = donors.findById(donor).orElseThrow(UnknownDonorException::new);
        // Also when the value stays: staff reviewed it, so a pending correction request is answered.
        corrections.resolve(donor, staff, clock.instant());
        if (before.bloodTypeConfirmed() && before.bloodType() == type) {
            return; // Repeating a confirmation changes nothing else.
        }
        Donor after = before.confirmBloodType(type);
        if (!donors.update(after, before.version())) {
            throw new ConcurrentChangeException();
        }
        List<ProfileChange> changes = new ArrayList<>(after.profile().changesSince(before.profile()));
        if (!before.bloodTypeConfirmed()) {
            changes.add(new ProfileChange("bloodTypeConfirmed", "false"));
        }
        audit.record(donor, staff, changes, clock.instant());
    }

    /** Staff named a donor that does not exist. */
    public static class UnknownDonorException extends RuntimeException {
    }

    /** The profile changed while it was being confirmed: nothing was saved, and repeating is safe. */
    public static class ConcurrentChangeException extends RuntimeException {
    }
}
