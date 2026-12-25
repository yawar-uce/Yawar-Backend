package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.publication.PublicationStore;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** What waits to be published, in real ClickHouse. */
class PublicationStoreIT extends AbstractAnalyticsIT {

    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");

    @Autowired PublicationStore publications;

    @BeforeEach
    void nothingYet() {
        History.clear(clickHouse);
    }

    private static Publication shortage(String week, Instant at, int available) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bloodType", "O_NEG");
        payload.put("component", "RBC");
        payload.put("weekStart", week);
        payload.put("forecastDemand", 14.5);
        payload.put("availableUnits", available);
        payload.put("demo", true);
        payload.put("note", null);
        return Publication.of("analytics.shortage.predicted", "DEMO:O_NEG:RBC:" + week, 1, at, RUN, payload);
    }

    private long rows() {
        return clickHouse.query("SELECT count() AS n FROM publications FINAL", Map.of()).getFirst().path("n").asLong();
    }

    @Test
    void aMessageWaitsExactlyAsItWasWritten() {
        Publication written = shortage("2090-03-06", NOW, 6);

        boolean added = publications.add(written);

        assertThat(added).isTrue();
        assertThat(publications.pending(10)).containsExactly(written);
        assertThat(publications.pending(10)).hasSize(1);
        assertThat(publications.pending(10).getFirst().payload().keySet()).as("the members keep their order")
                .containsExactly("bloodType", "component", "weekStart", "forecastDemand", "availableUnits", "demo",
                        "note");
    }

    @Test
    void writingTheSameMessageAgainLeavesTheFirstOneAlone() {
        Publication first = shortage("2090-03-06", NOW, 6);
        Publication again = shortage("2090-03-06", NOW.plusSeconds(3600), 2);
        assertThat(again.eventId()).isEqualTo(first.eventId());

        assertThat(publications.add(first)).isTrue();
        assertThat(publications.add(again)).as("it was already there").isFalse();

        assertThat(rows()).isEqualTo(1);
        assertThat(publications.pending(10)).containsExactly(first);
    }

    @Test
    void aPublishedMessageDoesNotWaitAnyMoreAndWritingItAgainDoesNotBringItBack() {
        Publication one = shortage("2090-03-06", NOW, 6);
        Publication other = shortage("2090-03-13", NOW.plusSeconds(1), 6);
        assertThat(publications.add(one)).isTrue();
        assertThat(publications.add(other)).isTrue();

        publications.published(one, NOW.plusSeconds(5));
        publications.published(one, NOW.plusSeconds(9));

        assertThat(publications.pending(10)).containsExactly(other);
        assertThat(publications.add(one)).as("the week was already announced").isFalse();
        assertThat(publications.pending(10)).containsExactly(other);
        assertThat(rows()).isEqualTo(2);
        assertThat(clickHouse.query("""
                SELECT toUnixTimestamp64Milli(assumeNotNull(published_at)) AS at FROM publications FINAL
                WHERE published_at IS NOT NULL
                """, Map.of())).extracting(row -> Instant.ofEpochMilli(row.path("at").asLong()))
                .hasSize(1).first().isIn(NOW.plusSeconds(5), NOW.plusSeconds(9));
    }

    @Test
    void whatWaitsComesTheOldestFirstAndNoMoreThanAskedFor() {
        Publication third = shortage("2090-03-20", NOW.plusSeconds(30), 6);
        Publication first = shortage("2090-03-06", NOW.plusSeconds(10), 6);
        Publication second = shortage("2090-03-13", NOW.plusSeconds(20), 6);
        assertThat(publications.add(third)).isTrue();
        assertThat(publications.add(first)).isTrue();
        assertThat(publications.add(second)).isTrue();

        assertThat(publications.pending(10)).containsExactly(first, second, third);
        assertThat(publications.pending(2)).containsExactly(first, second);
    }

    @Test
    void withoutClickHouseItSaysSoAndNothingIsLost() {
        Publication written = shortage("2090-03-06", NOW, 6);
        assertThat(publications.add(written)).isTrue();
        LINE.cut();
        try {
            assertThatThrownBy(() -> publications.pending(10)).isInstanceOf(AnalyticsUnavailableException.class);
            assertThatThrownBy(() -> publications.add(shortage("2090-03-13", NOW, 6)))
                    .isInstanceOf(AnalyticsUnavailableException.class);
            assertThatThrownBy(() -> publications.published(written, NOW))
                    .isInstanceOf(AnalyticsUnavailableException.class);
        } finally {
            LINE.restore();
        }
        eventually(PATIENCE, () -> assertThat(publications.pending(10)).containsExactly(written));
    }
}
