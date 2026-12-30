package ec.yawar.analytics.application.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PublicationRelayTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");

    private final InMemoryPublications store = new InMemoryPublications();
    private final List<Publication> sent = new ArrayList<>();
    /** How many of the next messages the broker does not confirm. */
    private int brokerFailures;
    /** What happens in the middle of sending a message, once. */
    private Runnable meanwhile;

    private final EventPublisher publisher = publication -> {
        if (brokerFailures > 0) {
            brokerFailures--;
            throw new PublicationFailedException("no publisher confirm within timeout");
        }
        if (meanwhile != null) {
            Runnable once = meanwhile;
            meanwhile = null;
            once.run();
        }
        sent.add(publication);
    };

    private final PublicationRelay relay = new PublicationRelay(store, publisher, Clock.fixed(NOW, ZoneOffset.UTC));

    /** The shortage of a week: the later the week, the later it was written. */
    private Publication shortage(int week) {
        Publication publication = Publication.of("analytics.shortage.predicted", "REAL:O_NEG:RBC:week-" + week, 1,
                NOW.minusSeconds(1000L - week), RUN, Map.of("week", week));
        store.add(publication);
        return publication;
    }

    @Test
    void itPublishesWhatWaitsTheOldestFirstAndMarksIt() {
        Publication second = shortage(2);
        Publication first = shortage(1);

        int published = relay.relay();

        assertThat(published).isEqualTo(2);
        assertThat(sent).containsExactly(first, second);
        assertThat(store.publishedAt).containsOnlyKeys(first.eventId(), second.eventId());
        assertThat(store.publishedAt.values()).containsOnly(NOW);
        assertThat(relay.relay()).as("nothing waits any more").isZero();
        assertThat(sent).hasSize(2);
    }

    @Test
    void ifItStopsBeforePublishingTheMessageStillWaitsAndGoesOutOnceInTheNextRound() {
        Publication first = shortage(1);
        Publication second = shortage(2);
        brokerFailures = 1;

        int published = relay.relay();

        assertThat(published).isZero();
        assertThat(sent).as("nothing overtakes the one that failed").isEmpty();
        assertThat(store.publishedAt).isEmpty();
        assertThat(store.pending(10)).containsExactly(first, second);

        assertThat(relay.relay()).isEqualTo(2);
        assertThat(sent).containsExactly(first, second);
        assertThat(store.pending(10)).isEmpty();
    }

    @Test
    void ifItStopsAfterPublishingAndBeforeMarkingTheRepeatedMessageHasTheSameId() {
        Publication first = shortage(1);
        store.failureOfTheMark = new AnalyticsUnavailableException("down", null);

        assertThatThrownBy(relay::relay).isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(sent).containsExactly(first);
        assertThat(store.pending(10)).as("nobody knows that it went out").containsExactly(first);

        assertThat(relay.relay()).isEqualTo(1);

        assertThat(sent).hasSize(2);
        assertThat(sent).extracting(Publication::eventId).containsOnly(first.eventId());
        assertThat(sent.get(1)).as("the very same message").isEqualTo(sent.get(0));
        assertThat(store.pending(10)).isEmpty();
    }

    @Test
    void whenTwoReplicasTakeTheSameMessageItGoesOutTwiceWithTheSameIdAndIsMarkedOnce() {
        Publication first = shortage(1);
        PublicationRelay otherReplica = new PublicationRelay(store, publisher,
                Clock.fixed(NOW.plusSeconds(1), ZoneOffset.UTC));
        // While this replica is sending the message, the other one runs its whole round.
        meanwhile = () -> assertThat(otherReplica.relay()).isEqualTo(1);

        int published = relay.relay();

        assertThat(published).isEqualTo(1);
        assertThat(sent).hasSize(2);
        assertThat(sent).extracting(Publication::eventId).containsOnly(first.eventId());
        assertThat(store.publishedAt).containsOnlyKeys(first.eventId());
        assertThat(store.pending(10)).isEmpty();
    }

    @Test
    void aRoundGoesOnUntilNothingWaits() {
        for (int week = 1; week <= 2 * PublicationRelay.BATCH + 50; week++) {
            shortage(week);
        }

        int published = relay.relay();

        assertThat(published).isEqualTo(250);
        assertThat(sent).hasSize(250);
        assertThat(sent).extracting(Publication::eventId).doesNotHaveDuplicates();
        assertThat(store.pending(10)).isEmpty();
    }

    @Test
    void whenTheDatabaseDoesNotAnswerNothingIsSent() {
        shortage(1);
        store.failure = new AnalyticsUnavailableException("down", null);

        assertThatThrownBy(relay::relay).isInstanceOf(AnalyticsUnavailableException.class);

        assertThat(sent).isEmpty();
    }
}
