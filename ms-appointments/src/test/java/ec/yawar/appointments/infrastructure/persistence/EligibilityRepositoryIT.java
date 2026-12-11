package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

class EligibilityRepositoryIT extends AbstractPersistenceIT {

    @Autowired EligibilityRepository eligibilities;

    private static Eligibility row(DonorId donor, String user, boolean eligible, LocalDate next, long version) {
        return new Eligibility(donor, user, eligible, next, true, version);
    }

    @Test
    void upsertIfNewerInsertsReplacesAndIgnoresOlderOrEqualVersions() {
        DonorId donor = new DonorId(UUID.randomUUID());
        LocalDate next = LocalDate.of(2090, 7, 1);

        assertThat(eligibilities.upsertIfNewer(row(donor, "sub-1", true, null, 3))).isTrue();
        assertThat(eligibilities.upsertIfNewer(row(donor, "sub-1", false, next, 2))).isFalse(); // older
        assertThat(eligibilities.upsertIfNewer(row(donor, "sub-1", false, next, 3))).isFalse(); // redelivered
        assertThat(eligibilities.findByDonorId(donor)).hasValueSatisfying(e -> {
            assertThat(e.eligible()).isTrue();
            assertThat(e.nextEligibleDate()).isNull();
            assertThat(e.aggregateVersion()).isEqualTo(3);
        });

        assertThat(eligibilities.upsertIfNewer(row(donor, "sub-1", false, next, 4))).isTrue();
        assertThat(eligibilities.findByUserId("sub-1")).hasValueSatisfying(e -> {
            assertThat(e.donorId()).isEqualTo(donor);
            assertThat(e.eligible()).isFalse();
            assertThat(e.nextEligibleDate()).isEqualTo(next);
            assertThat(e.profileComplete()).isTrue();
            assertThat(e.aggregateVersion()).isEqualTo(4);
        });
    }

    @Test
    void unknownDonorsAndUsersAreEmpty() {
        assertThat(eligibilities.findByUserId("nobody")).isEmpty();
        assertThat(eligibilities.findByDonorId(new DonorId(UUID.randomUUID()))).isEmpty();
    }

    // The Keycloak subject moved to another donor: the event is applied (no dead-letter queue) and the old row loses
    // it.
    @Test
    void aSubjectMovingToAnotherDonorIsAppliedAndClearedFromTheOldRow() {
        DonorId first = new DonorId(UUID.randomUUID());
        DonorId second = new DonorId(UUID.randomUUID());
        eligibilities.upsertIfNewer(row(first, "sub-2", true, null, 1));

        assertThat(eligibilities.upsertIfNewer(row(second, "sub-2", true, null, 1))).isTrue();

        assertThat(eligibilities.findByUserId("sub-2")).hasValueSatisfying(e -> assertThat(e.donorId())
                .isEqualTo(second));
        assertThat(eligibilities.findByDonorId(first)).hasValueSatisfying(e -> {
            assertThat(e.userId()).isNull();
            assertThat(e.eligible()).isTrue();
        });
        // The donor that lost the subject gets one again with its next event.
        assertThat(eligibilities.upsertIfNewer(row(first, "sub-3", true, null, 2))).isTrue();
        assertThat(eligibilities.findByUserId("sub-3")).hasValueSatisfying(e -> assertThat(e.donorId())
                .isEqualTo(first));
        assertThat(eligibilities.findByUserId("sub-2")).hasValueSatisfying(e -> assertThat(e.donorId())
                .isEqualTo(second));
    }

    @Test
    void anIgnoredOldEventDoesNotTakeTheSubjectAwayFromItsOwner() {
        DonorId owner = new DonorId(UUID.randomUUID());
        DonorId other = new DonorId(UUID.randomUUID());
        eligibilities.upsertIfNewer(row(owner, "sub-4", true, null, 1));
        eligibilities.upsertIfNewer(row(other, "sub-5", true, null, 5));

        // Version 5 is stored for "other": this event is old and ignored, so "sub-4" stays with its owner.
        assertThat(eligibilities.upsertIfNewer(row(other, "sub-4", true, null, 5))).isFalse();

        assertThat(eligibilities.findByUserId("sub-4")).hasValueSatisfying(e -> assertThat(e.donorId())
                .isEqualTo(owner));
        assertThat(eligibilities.findByUserId("sub-5")).hasValueSatisfying(e -> assertThat(e.donorId())
                .isEqualTo(other));
    }

    // The event of an anonymized donor has no subject: it is applied, the donor's row loses its subject, nobody else's.
    @Test
    void anEventWithoutASubjectClearsTheDonorsSubjectAndTakesNobodyElsesAway() {
        DonorId anonymized = new DonorId(UUID.randomUUID());
        DonorId other = new DonorId(UUID.randomUUID());
        eligibilities.upsertIfNewer(row(anonymized, "sub-7", true, null, 1));
        eligibilities.upsertIfNewer(row(other, "sub-8", true, null, 1));

        assertThat(eligibilities.upsertIfNewer(row(anonymized, null, false, null, 2))).isTrue();

        assertThat(eligibilities.findByUserId("sub-7")).isEmpty();
        assertThat(eligibilities.findByDonorId(anonymized)).hasValueSatisfying(e -> {
            assertThat(e.userId()).isNull();
            assertThat(e.eligible()).isFalse();
            assertThat(e.aggregateVersion()).isEqualTo(2);
        });
        assertThat(eligibilities.findByUserId("sub-8")).hasValueSatisfying(e -> assertThat(e.donorId())
                .isEqualTo(other));
        // An older event without a subject changes nothing, and a new donor may arrive without one.
        assertThat(eligibilities.upsertIfNewer(row(anonymized, null, true, null, 1))).isFalse();
        DonorId fresh = new DonorId(UUID.randomUUID());
        assertThat(eligibilities.upsertIfNewer(row(fresh, null, true, null, 1))).isTrue();
        assertThat(eligibilities.findByDonorId(fresh)).hasValueSatisfying(e -> assertThat(e.userId()).isNull());
    }

    @Test
    void theSchemaStillRefusesTwoDonorsWithTheSameSubject() {
        eligibilities.upsertIfNewer(row(new DonorId(UUID.randomUUID()), "sub-6", true, null, 1));

        assertThatThrownBy(() -> jdbc.sql("INSERT INTO eligibility (donor_id, user_id, eligible, profile_complete, "
                        + "aggregate_version) VALUES (?, 'sub-6', true, true, 1)").param(UUID.randomUUID()).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
