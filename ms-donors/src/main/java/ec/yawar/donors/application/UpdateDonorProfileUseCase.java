package ec.yawar.donors.application;

import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.ProfileCompleted;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Clock;
import java.util.function.LongPredicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saves the complementary profile of the caller (HU-03). The change that completes it publishes ProfileCompleted in the
 * same transaction. The version the caller read must still be the current one.
 */
@Service
public class UpdateDonorProfileUseCase {

    static final String EVENT_TYPE = "donors.profile.completed";

    private final DonorRepository donors;
    private final ConsentRepository consents;
    private final Outbox outbox;
    private final Clock clock;

    public UpdateDonorProfileUseCase(DonorRepository donors, ConsentRepository consents, Outbox outbox, Clock clock) {
        this.donors = donors;
        this.consents = consents;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public DonorProfile execute(UserId userId, LongPredicate expectedVersion, ProfileData profile) {
        Donor before = donors.findByUserId(userId).orElseThrow(DonorNotFoundException::new);
        if (!expectedVersion.test(before.version())) {
            throw new StaleProfileException();
        }
        Donor after = new Donor(before.id(), before.userId(), profile, before.version() + 1);
        // The version is checked again by the database: of two simultaneous saves only one finds it.
        if (!donors.update(after, before.version())) {
            throw new StaleProfileException();
        }
        if (!before.profileComplete() && after.profileComplete()) {
            outbox.append(OutboxMessage.event(EVENT_TYPE, "donor", after.id().toString(), after.version(),
                    ProfileCompleted.of(before, clock.instant())));
        }
        return new DonorProfile(after, consents.findByDonor(after.id()));
    }
}
