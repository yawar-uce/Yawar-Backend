package ec.yawar.distribution.domain;

import java.time.Instant;
import java.util.UUID;

/** A unit ms-inventory holds for a request. The ids belong to ms-inventory. */
public record ReservedUnit(UUID unitId, UUID bankId, Instant expiresAt) {
}
