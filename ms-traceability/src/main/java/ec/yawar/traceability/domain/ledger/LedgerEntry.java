package ec.yawar.traceability.domain.ledger;

import static ec.yawar.traceability.domain.ledger.JsonText.quote;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

/**
 * One row of the ledger, chained to the one before by its hash. The form that is hashed is documented in
 * {@code docs/asyncapi/ms-traceability.yaml}: changing it breaks the verification of every row already written.
 */
public record LedgerEntry(long position, DomainEvent event, Instant recordedAt, String previousHash, String hash) {

    /** The row that follows {@code head}. The instants are cut to microseconds, what the database keeps. */
    public static LedgerEntry after(LedgerHead head, DomainEvent event, Instant recordedAt) {
        long position = head.position() + 1;
        DomainEvent kept = new DomainEvent(event.eventId(), event.eventType(), event.aggregateId(),
                event.aggregateVersion(), event.occurredAt().truncatedTo(ChronoUnit.MICROS), event.producer(),
                event.correlationId(), event.payload());
        Instant recorded = recordedAt.truncatedTo(ChronoUnit.MICROS);
        return new LedgerEntry(position, kept, recorded, head.hash(), hash(position, kept, recorded, head.hash()));
    }

    /** Whether the content is still the one that was hashed. */
    public boolean isIntact() {
        return hash(position, event, recordedAt, previousHash).equals(hash);
    }

    public LedgerHead asHead() {
        return new LedgerHead(position, hash);
    }

    private static String hash(long position, DomainEvent event, Instant recordedAt, String previousHash) {
        String form = "{\"aggregateId\":" + quote(event.aggregateId())
                + ",\"aggregateVersion\":" + event.aggregateVersion()
                + ",\"correlationId\":" + quote(event.correlationId())
                + ",\"eventId\":" + quote(event.eventId().toString())
                + ",\"eventType\":" + quote(event.eventType())
                + ",\"occurredAt\":" + quote(event.occurredAt().toString())
                + ",\"payload\":" + event.payload()
                + ",\"position\":" + position
                + ",\"previousHash\":" + quote(previousHash)
                + ",\"producer\":" + quote(event.producer())
                + ",\"recordedAt\":" + quote(recordedAt.toString()) + "}";
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(form.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
    }
}
