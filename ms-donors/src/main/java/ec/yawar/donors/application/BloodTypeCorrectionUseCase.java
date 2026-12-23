package ec.yawar.donors.application;

import ec.yawar.donors.application.port.BloodTypeCorrections;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.UserId;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The donor asks staff to review a confirmed blood type, and staff see what is pending (HU-04 scenario 2). A staff
 * confirmation closes the request.
 */
@Service
public class BloodTypeCorrectionUseCase {

    static final int PAGE = 100;

    private final DonorRepository donors;
    private final BloodTypeCorrections corrections;
    private final Clock clock;

    public BloodTypeCorrectionUseCase(DonorRepository donors, BloodTypeCorrections corrections, Clock clock) {
        this.donors = donors;
        this.corrections = corrections;
        this.clock = clock;
    }

    /** Asking again while a request is open changes nothing. */
    @Transactional
    public void request(UserId userId) {
        Donor donor = donors.findByUserId(userId).orElseThrow(DonorNotFoundException::new);
        if (!donor.bloodTypeConfirmed()) {
            throw new NotConfirmedException();
        }
        corrections.open(donor.id(), clock.instant());
    }

    @Transactional(readOnly = true)
    public List<BloodTypeCorrections.Pending> pending() {
        return corrections.findOpen(PAGE);
    }

    /** There is nothing for staff to correct: the donor can still edit the blood type. */
    public static class NotConfirmedException extends RuntimeException {
    }
}
