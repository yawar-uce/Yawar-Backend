package ec.yawar.traceability.domain.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The hash chain, against the form written in {@code docs/asyncapi/ms-traceability.yaml}. */
class LedgerEntryTest {

    private static final Instant OCCURRED = Instant.parse("2026-12-23T15:00:00.123456789Z");
    private static final Instant RECORDED = Instant.parse("2026-12-23T15:00:01.5Z");
    private static final DomainEvent EVENT = new DomainEvent(UUID.fromString("0b8f5c1e-3f0a-4d57-9b57-0a3f6c2d1e01"),
            "inventory.unit.registered", "unit-1", 3, OCCURRED, "ms-inventory", "corr \"ñ\"\n",
            "{\"component\":\"RBC\"}");

    @Test
    void theFirstRowIsChainedToZeros() {
        LedgerEntry first = LedgerEntry.after(LedgerHead.GENESIS, EVENT, RECORDED);

        assertThat(first.position()).isEqualTo(1);
        assertThat(first.previousHash()).isEqualTo("0".repeat(64));
    }

    @Test
    void theHashIsTheSha256OfTheDocumentedForm() throws Exception {
        String documented = "{\"aggregateId\":\"unit-1\",\"aggregateVersion\":3,\"correlationId\":\"corr \\\"ñ\\\"\\n\","
                + "\"eventId\":\"0b8f5c1e-3f0a-4d57-9b57-0a3f6c2d1e01\",\"eventType\":\"inventory.unit.registered\","
                + "\"occurredAt\":\"2026-12-23T15:00:00.123456Z\",\"payload\":{\"component\":\"RBC\"},\"position\":1,"
                + "\"previousHash\":\"" + "0".repeat(64) + "\",\"producer\":\"ms-inventory\","
                + "\"recordedAt\":\"2026-12-23T15:00:01.500Z\"}";

        LedgerEntry entry = LedgerEntry.after(LedgerHead.GENESIS, EVENT, RECORDED);

        assertThat(entry.hash()).isEqualTo(HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(documented.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void theInstantsAreCutToWhatTheDatabaseKeeps() {
        LedgerEntry entry = LedgerEntry.after(LedgerHead.GENESIS, EVENT, RECORDED.plusNanos(1));

        assertThat(entry.event().occurredAt()).isEqualTo(Instant.parse("2026-12-23T15:00:00.123456Z"));
        assertThat(entry.recordedAt()).isEqualTo(RECORDED);
    }

    @Test
    void eachRowKeepsTheHashOfTheOneBefore() {
        LedgerEntry first = LedgerEntry.after(LedgerHead.GENESIS, EVENT, RECORDED);
        LedgerEntry second = LedgerEntry.after(first.asHead(), EVENT, RECORDED);

        assertThat(second.position()).isEqualTo(2);
        assertThat(second.previousHash()).isEqualTo(first.hash());
        assertThat(second.hash()).isNotEqualTo(first.hash());
    }

    @Test
    void aRowIsIntactUntilAnyOfItsFieldsChanges() {
        LedgerEntry e = LedgerEntry.after(LedgerHead.GENESIS, EVENT, RECORDED);
        DomainEvent v = e.event();
        List<LedgerEntry> changed = List.of(
                new LedgerEntry(2, v, e.recordedAt(), e.previousHash(), e.hash()),
                new LedgerEntry(1, v, e.recordedAt().plusMillis(1), e.previousHash(), e.hash()),
                new LedgerEntry(1, v, e.recordedAt(), "1".repeat(64), e.hash()),
                with(e, new DomainEvent(UUID.randomUUID(), v.eventType(), v.aggregateId(), v.aggregateVersion(),
                        v.occurredAt(), v.producer(), v.correlationId(), v.payload())),
                with(e, new DomainEvent(v.eventId(), "x", v.aggregateId(), v.aggregateVersion(), v.occurredAt(),
                        v.producer(), v.correlationId(), v.payload())),
                with(e, new DomainEvent(v.eventId(), v.eventType(), "x", v.aggregateVersion(), v.occurredAt(),
                        v.producer(), v.correlationId(), v.payload())),
                with(e, new DomainEvent(v.eventId(), v.eventType(), v.aggregateId(), 4, v.occurredAt(), v.producer(),
                        v.correlationId(), v.payload())),
                with(e, new DomainEvent(v.eventId(), v.eventType(), v.aggregateId(), v.aggregateVersion(),
                        v.occurredAt().plusMillis(1), v.producer(), v.correlationId(), v.payload())),
                with(e, new DomainEvent(v.eventId(), v.eventType(), v.aggregateId(), v.aggregateVersion(),
                        v.occurredAt(), "x", v.correlationId(), v.payload())),
                with(e, new DomainEvent(v.eventId(), v.eventType(), v.aggregateId(), v.aggregateVersion(),
                        v.occurredAt(), v.producer(), "x", v.payload())),
                with(e, new DomainEvent(v.eventId(), v.eventType(), v.aggregateId(), v.aggregateVersion(),
                        v.occurredAt(), v.producer(), v.correlationId(), "{}")));

        assertThat(e.isIntact()).isTrue();
        assertThat(changed).noneMatch(LedgerEntry::isIntact);
    }

    private static LedgerEntry with(LedgerEntry e, DomainEvent event) {
        return new LedgerEntry(e.position(), event, e.recordedAt(), e.previousHash(), e.hash());
    }
}
