package ec.yawar.analytics.domain.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PublicationTest {

    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");
    private static final Instant AT = Instant.parse("2090-03-04T15:00:00Z");

    @Test
    void theIdComesFromWhatTheMessageSaysSoSayingItAgainIsTheSameMessage() {
        UUID id = Publication.idOf("analytics.shortage.predicted", "DEMO:O_NEG:RBC:2090-03-06", 1);

        assertThat(Publication.idOf("analytics.shortage.predicted", "DEMO:O_NEG:RBC:2090-03-06", 1)).isEqualTo(id);
        assertThat(id.version()).as("a name-based UUID: it does not depend on the replica or on the moment")
                .isEqualTo(3);
        assertThat(Publication.idOf("analytics.shortage.predicted", "DEMO:O_NEG:RBC:2090-03-13", 1)).isNotEqualTo(id);
        assertThat(Publication.idOf("analytics.shortage.predicted", "REAL:O_NEG:RBC:2090-03-06", 1)).isNotEqualTo(id);
        assertThat(Publication.idOf("analytics.forecast.updated", "DEMO:O_NEG:RBC:2090-03-06", 1)).isNotEqualTo(id);
        assertThat(Publication.idOf("analytics.shortage.predicted", "DEMO:O_NEG:RBC:2090-03-06", 2)).isNotEqualTo(id);
    }

    @Test
    void aPublicationCarriesTheRunThatCausedItAndTheIdOfWhatItSays() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("modelVersion", 3);
        payload.put("dataset", "DEMO");
        payload.put("wape", null);

        Publication publication = Publication.of("analytics.forecast.updated", "DEMO", 3, AT, RUN, payload);
        Publication again = Publication.of("analytics.forecast.updated", "DEMO", 3, AT.plusSeconds(60),
                UUID.randomUUID(), Map.of());

        assertThat(publication.eventId()).isEqualTo(Publication.idOf("analytics.forecast.updated", "DEMO", 3));
        assertThat(again.eventId()).as("said again by another run, later").isEqualTo(publication.eventId());
        assertThat(publication.eventType()).isEqualTo("analytics.forecast.updated");
        assertThat(publication.aggregateId()).isEqualTo("DEMO");
        assertThat(publication.aggregateVersion()).isEqualTo(3);
        assertThat(publication.occurredAt()).isEqualTo(AT);
        assertThat(publication.correlationId()).isEqualTo(RUN.toString());
        assertThat(publication.payload().keySet()).containsExactly("modelVersion", "dataset", "wape");
        assertThat(publication.payload()).containsEntry("wape", null);
    }

    @Test
    void whatItSaysCannotBeChangedAfterwards() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("dataset", "DEMO");
        Publication publication = Publication.of("analytics.forecast.updated", "DEMO", 3, AT, RUN, payload);

        payload.put("dataset", "REAL");

        assertThat(publication.payload()).containsEntry("dataset", "DEMO");
        assertThatThrownBy(() -> publication.payload().put("more", 1))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(Publication.of("analytics.forecast.updated", "DEMO", 3, AT, RUN, payload).eventId())
                .isEqualTo(publication.eventId());
    }
}
