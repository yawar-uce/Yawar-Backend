package ec.yawar.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.traceability.application.chain.RebuildChains;
import ec.yawar.traceability.application.chain.UnitChains;
import ec.yawar.traceability.application.ledger.RecordEvent;
import ec.yawar.traceability.domain.chain.ChainEvent;
import ec.yawar.traceability.domain.chain.Story;
import ec.yawar.traceability.domain.chain.UnitChain;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The chains in PostgreSQL: the same rows whatever the order of arrival, and all of them again from the ledger. */
class ChainProjectionIT extends AbstractTraceabilityIT {

    @Autowired RecordEvent recordEvent;
    @Autowired UnitChains chains;
    @Autowired RebuildChains rebuild;

    private final Story story = new Story();
    private final UUID request = UUID.randomUUID();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final UUID excursion = UUID.randomUUID();

    @BeforeEach
    void aUnitThatWasReservedTwice() {
        emptyTheLedger();
        story.donated().registered().requested(request, "quito-hcam").available().reserved(first, request)
                .excursion(excursion, story.fridge, true).blocked("COLD_CHAIN_EXCURSION", excursion, first)
                .released(first, request, "UNIT_BLOCKED", story.other).available()
                .excursion(UUID.randomUUID(), story.fridge, false).reserved(second, request)
                .dispatched(second, request).delivered(second, request);
    }

    @Test
    void theEventsOfTheBrokerBecomeOneRowPerUnit() {
        story.events.forEach(e -> publish(e.eventType(), e.aggregateId(), e.aggregateVersion(), json(e.payload())));

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(summary(story.unit)).containsEntry("state", "DELIVERED")
                .containsEntry("donor_id", story.donor).containsEntry("donation_id", story.donation)
                .containsEntry("hospital_code", "quito-hcam").containsEntry("request_id", request)
                .containsEntry("component", "RBC").containsEntry("blood_type", "O_NEG")
                .containsEntry("missing", "{}"));
        assertThat(summary(story.other)).containsEntry("state", "DELIVERED")
                .containsEntry("missing", "{DONATION,REGISTRATION}");
    }

    @Test
    void anyOrderOfArrivalLeavesTheSameRowsAndTheSameChain() {
        record(story.events);
        List<Map<String, Object>> rows = projection();
        UnitChain chain = chains.find(story.unit).orElseThrow();
        assertThat(rows).hasSize(2);
        assertThat(chain.state()).isEqualTo(UnitChain.State.DELIVERED);
        assertThat(chain.excursions()).as("the one that blocked it and the one of its fridge").hasSize(2);

        Random random = new Random(381);
        for (int i = 0; i < 15; i++) {
            List<ChainEvent> shuffled = new ArrayList<>(story.events);
            Collections.shuffle(shuffled, random);
            emptyTheLedger();
            record(shuffled);

            assertThat(projection()).isEqualTo(rows);
            assertThat(chains.find(story.unit).orElseThrow()).usingRecursiveComparison()
                    .ignoringFields("timeline").isEqualTo(chain);
        }
    }

    @Test
    void aUnitThatNobodyNamesHasNoChain() {
        record(story.events);

        assertThat(chains.find(UUID.randomUUID())).isEmpty();
    }

    @Test
    void theProjectionIsBuiltAgainFromTheLedger() {
        record(story.events);
        List<Map<String, Object>> rows = projection();
        UUID ghost = UUID.randomUUID();
        jdbc.sql("DELETE FROM event_ref WHERE kind = 'UNIT'").update();
        jdbc.sql("INSERT INTO event_ref VALUES ('UNIT', gen_random_uuid(), 1)").update();
        jdbc.sql("DELETE FROM unit_link").update();
        jdbc.sql("UPDATE unit_trace SET state = 'UNKNOWN', donor_id = NULL").update();
        jdbc.sql("INSERT INTO unit_trace (unit_id, state, missing_links, last_event_at) VALUES (:id, 'UNKNOWN', '{}', "
                + "now())").param("id", ghost).update();
        jdbc.sql("INSERT INTO unit_link VALUES ('REQUEST', :request, :id)").param("request", request)
                .param("id", ghost).update();
        jdbc.sql("UPDATE projection_state SET version = 0").update();

        assertThat(rebuild.runIfOutdated()).isTrue();

        assertThat(projection()).isEqualTo(rows);
        assertThat(rebuild.runIfOutdated()).as("only once per version").isFalse();
    }

    @Test
    void theServiceBuildsTheProjectionWhenItStarts() {
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(jdbc.sql("SELECT version FROM projection_state")
                .query(Integer.class).single()).isEqualTo(RebuildChains.VERSION));
    }

    private void record(List<ChainEvent> events) {
        events.forEach(e -> recordEvent.record(new DomainEvent(e.eventId(), e.eventType(), e.aggregateId(),
                e.aggregateVersion(), e.occurredAt(), e.producer(), "c", json(e.payload()))));
    }

    private String json(Object value) {
        return codec.mapper().writeValueAsString(value);
    }

    private Map<String, Object> summary(UUID unit) {
        return jdbc.sql("SELECT *, missing_links::text AS missing FROM unit_trace WHERE unit_id = :id").param("id", unit)
                .query().listOfRows().stream().findFirst().orElse(Map.of());
    }

    /** Every row of the projection that does not depend on the positions. */
    private List<Map<String, Object>> projection() {
        return jdbc.sql("""
                SELECT u.unit_id, donation_id, donor_id, component, blood_type, state, state_reason, hospital_code,
                    request_id, missing_links::text AS missing, last_event_at::text AS latest,
                    (SELECT string_agg(kind || ref_id, ',' ORDER BY kind, ref_id) FROM unit_link l
                        WHERE l.unit_id = u.unit_id) AS links
                FROM unit_trace u ORDER BY u.unit_id""").query().listOfRows();
    }
}
