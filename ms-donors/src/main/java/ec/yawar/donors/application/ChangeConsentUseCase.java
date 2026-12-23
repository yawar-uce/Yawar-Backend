package ec.yawar.donors.application;

import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.ConsentGranted;
import ec.yawar.donors.domain.ConsentNotRevocableException;
import ec.yawar.donors.domain.ConsentPurpose;
import ec.yawar.donors.domain.ConsentRevoked;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Grants or revokes a consent of the caller (HU-05). The request states the wanted state, so repeating it changes
 * nothing. A real change moves the donor version (ADR-046) and publishes ConsentGranted or ConsentRevoked, all in one
 * transaction that locks the donor first ({@link DonorRepository#lockForChange}).
 */
@Service
public class ChangeConsentUseCase {

    static final String EVENT_TYPE = "donors.consent.revoked";
    static final String GRANTED_EVENT_TYPE = "donors.consent.granted";

    private final DonorRepository donors;
    private final ConsentRepository consents;
    private final Outbox outbox;
    private final Clock clock;
    private final String policyVersion;

    public ChangeConsentUseCase(DonorRepository donors, ConsentRepository consents, Outbox outbox, Clock clock,
                                @Value("${yawar.privacy.policy-version:2026-1}") String policyVersion) {
        this.donors = donors;
        this.consents = consents;
        this.outbox = outbox;
        this.clock = clock;
        this.policyVersion = policyVersion;
    }

    @Transactional
    public DonorProfile execute(UserId userId, ConsentPurpose purpose, boolean granted) {
        if (!granted && !purpose.revocable()) {
            throw new ConsentNotRevocableException();
        }
        DonorId id = donors.findByUserId(userId).orElseThrow(DonorNotFoundException::new).id();
        long version = donors.lockForChange(id);
        // Read under the lock: the profile returned is the one that belongs to the returned version.
        // Empty when the account was deleted while waiting for the lock.
        Donor donor = donors.findById(id).orElseThrow(DonorNotFoundException::new);
        if (granted) {
            // Microseconds, the precision of the column: the event, the export and the table then show the same instant.
            Instant grantedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            if (consents.grantIfAbsent(id, Consent.grant(purpose, policyVersion, grantedAt))) {
                version = donors.bumpVersion(id);
                outbox.append(OutboxMessage.event(GRANTED_EVENT_TYPE, "donor", id.toString(), version,
                        new ConsentGranted(id.value(), purpose, policyVersion, grantedAt)));
            }
        } else {
            Optional<Instant> revokedAt = consents.revokeActive(id, purpose, clock.instant());
            if (revokedAt.isPresent()) {
                version = donors.bumpVersion(id);
                outbox.append(OutboxMessage.event(EVENT_TYPE, "donor", id.toString(), version,
                        new ConsentRevoked(id.value(), purpose, revokedAt.get())));
            }
        }
        return new DonorProfile(donor.atVersion(version), consents.findByDonor(id));
    }
}
