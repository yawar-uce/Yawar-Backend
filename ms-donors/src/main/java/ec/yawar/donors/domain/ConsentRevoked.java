package ec.yawar.donors.domain;

import java.time.Instant;
import java.util.UUID;

/** Event: the donor revoked a consent. */
public record ConsentRevoked(UUID donorId, ConsentPurpose purpose, Instant revokedAt) {
}
