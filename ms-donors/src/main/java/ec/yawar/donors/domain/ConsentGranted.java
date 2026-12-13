package ec.yawar.donors.domain;

import java.time.Instant;
import java.util.UUID;

/** Event: the donor granted a consent that was not active (a repeated grant is not an event). */
public record ConsentGranted(UUID donorId, ConsentPurpose purpose, String policyVersion, Instant grantedAt) {
}
