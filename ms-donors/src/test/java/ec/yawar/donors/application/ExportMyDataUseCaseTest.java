package ec.yawar.donors.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.donors.application.ExportMyDataUseCase.ChangedBy;
import ec.yawar.donors.application.port.BloodTypeCorrections;
import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.ConsentPurpose;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.ProfileChange;
import ec.yawar.donors.domain.UserId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExportMyDataUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-08T15:00:00Z");

    private final DonorRepository donors = mock(DonorRepository.class);
    private final ConsentRepository consents = mock(ConsentRepository.class);
    private final ProfileAudit audit = mock(ProfileAudit.class);
    private final BloodTypeCorrections corrections = mock(BloodTypeCorrections.class);
    private final EligibilityService eligibility = mock(EligibilityService.class);
    private final ExportMyDataUseCase useCase = new ExportMyDataUseCase(donors, consents, audit, corrections,
            Clock.fixed(NOW, ZoneOffset.UTC), eligibility);
    private final UserId account = new UserId(UUID.randomUUID());
    private final Donor donor = Donor.register(account);

    @Test
    void gathersTheDataOfTheCallersDonor() {
        Consent revoked = Consent.grant(ConsentPurpose.COMMUNICATIONS, "2026-1", NOW.minusSeconds(60))
                .revoke(NOW.minusSeconds(30));
        var request = new BloodTypeCorrections.Request(NOW.minusSeconds(20), null);
        when(donors.findByUserId(account)).thenReturn(Optional.of(donor));
        when(donors.bloodTypeConfirmedAt(donor.id())).thenReturn(Optional.of(NOW.minusSeconds(90)));
        when(consents.findByDonor(donor.id())).thenReturn(List.of(revoked));
        when(corrections.findByDonor(donor.id())).thenReturn(List.of(request));
        when(eligibility.lastDonationDate(donor.id())).thenReturn(Optional.of(LocalDate.of(2026, 12, 1)));
        when(eligibility.nextEligibleDate(donor.id())).thenReturn(LocalDate.of(2027, 3, 1));

        var export = useCase.execute(account);

        assertThat(export.donor()).isEqualTo(donor);
        assertThat(export.bloodTypeConfirmedAt()).isEqualTo(NOW.minusSeconds(90));
        assertThat(export.consents()).containsExactly(revoked);
        assertThat(export.corrections()).containsExactly(request);
        assertThat(export.lastDonationDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(export.nextEligibleDate()).isEqualTo(LocalDate.of(2027, 3, 1));
        assertThat(export.exportedAt()).isEqualTo(NOW);
    }

    @Test
    void aChangeByAnotherAccountIsReportedAsStaffWithoutItsIdentifier() {
        UserId staff = new UserId(UUID.randomUUID());
        when(donors.findByUserId(account)).thenReturn(Optional.of(donor));
        when(audit.findByDonor(donor.id())).thenReturn(List.of(
                new ProfileAudit.Entry(account, new ProfileChange("phone", "0991234567"), NOW.minusSeconds(20)),
                new ProfileAudit.Entry(staff, new ProfileChange("bloodType", "O+"), NOW.minusSeconds(10))));

        var export = useCase.execute(account);

        assertThat(export.changes()).extracting(ExportMyDataUseCase.Change::changedBy)
                .containsExactly(ChangedBy.SELF, ChangedBy.STAFF);
        assertThat(export.changes()).extracting(c -> c.change().previousValue())
                .containsExactly("0991234567", "O+");
        // Not even a stray log of the result tells who the staff member was, or the previous values.
        assertThat(export.toString()).doesNotContain(staff.toString(), "0991234567");
    }

    @Test
    void anAccountWithoutAProfileHasNothingToExport() {
        when(donors.findByUserId(account)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(account)).isInstanceOf(DonorNotFoundException.class);
        verifyNoInteractions(consents, audit, corrections);
    }
}
