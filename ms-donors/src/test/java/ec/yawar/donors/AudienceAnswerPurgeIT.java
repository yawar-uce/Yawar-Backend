package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.donors.infrastructure.scheduling.AudienceAnswerPurgeJob;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.support.CronExpression;

/**
 * The answers to donors.resolve-audience hold donor ids, so their outbox rows are deleted at most one hour after they
 * were published (YAW-407). Time is the instant given to the job, never a wait. That instant lies in the year 2000:
 * the rows other tests publish today are far after it, so this test cannot delete them.
 */
class AudienceAnswerPurgeIT extends AbstractDonorsIT {

    private static final Instant NOW = Instant.parse("2000-01-01T12:00:00Z");
    private static final String ANSWER = "campaigns.audience-resolved";

    @Autowired AudienceAnswerPurgeJob job;
    @Autowired Environment environment;

    @Test
    void aPublishedAnswerIsDeletedOnceItsRetentionHasPassed() {
        UUID donor = UUID.randomUUID();
        UUID old = answer(donor, NOW.minus(Duration.ofMinutes(31)));
        UUID onTheLimit = answer(donor, NOW.minus(Duration.ofMinutes(30)));
        UUID recent = answer(donor, NOW.minus(Duration.ofMinutes(29)));
        UUID notPublished = answer(donor, null);

        int deleted = job.purge(NOW);

        assertThat(deleted).isEqualTo(2);
        assertThat(exists(old)).isFalse();
        assertThat(exists(onTheLimit)).isFalse();
        // Not yet: ms-campaigns may still be waiting for the broker to hand it over.
        assertThat(exists(recent)).isTrue();
        assertThat(exists(notPublished)).isTrue();
        assertThat(job.purge(NOW)).isZero();

        assertThat(job.purge(NOW.plus(Duration.ofMinutes(1)))).isEqualTo(1);
        assertThat(exists(recent)).isFalse();
        assertThat(exists(notPublished)).isTrue();
        jdbc.sql("DELETE FROM outbox WHERE id = ?").param(notPublished).update();
    }

    @Test
    void afterThePurgeNoRowOfTheOutboxNamesTheDonorAnyMore() {
        UUID donor = UUID.randomUUID();
        answer(donor, NOW.minus(Duration.ofMinutes(45)));
        answer(donor, NOW.minus(Duration.ofHours(3)));
        assertThat(rowsNaming(donor)).isEqualTo(2);

        job.purge(NOW);

        assertThat(rowsNaming(donor)).isZero();
    }

    @Test
    void theEventsOfTheDonorsAreNotItsBusiness() {
        UUID donor = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        jdbc.sql("INSERT INTO outbox (id, aggregate_type, aggregate_id, aggregate_version, event_type, exchange, "
                        + "routing_key, payload, trace_context, published_at) VALUES (?, 'donor', ?, 1, "
                        + "'donors.consent.revoked', 'yawar.events', 'donors.consent.revoked', '{}'::jsonb, '{}'::jsonb, ?)")
                .params(event, donor.toString(), Timestamp.from(NOW.minus(Duration.ofDays(2)))).update();

        job.purge(NOW);

        assertThat(exists(event)).isTrue();
        jdbc.sql("DELETE FROM outbox WHERE id = ?").param(event).update();
    }

    @Test
    void asConfiguredAnAnswerNeverOutlivesTheHour() {
        Duration retention = environment.getProperty("yawar.donors.audience.answer-retention", Duration.class);
        String schedule = environment.getProperty("yawar.donors.audience.purge-cron");
        assertThat(retention).as("yawar.donors.audience.answer-retention").isNotNull();
        assertThat(schedule).as("yawar.donors.audience.purge-cron").isNotNull();
        CronExpression cron = CronExpression.parse(schedule);
        // The longest wait between two runs of the job, over one day.
        ZonedDateTime run = cron.next(ZonedDateTime.of(2027, 1, 11, 0, 0, 0, 0, ZoneOffset.UTC));
        Duration longestGap = Duration.ZERO;
        for (int i = 0; i < 500; i++) {
            ZonedDateTime next = cron.next(run);
            Duration gap = Duration.between(run, next);
            longestGap = gap.compareTo(longestGap) > 0 ? gap : longestGap;
            run = next;
        }

        assertThat(retention.plus(longestGap)).isLessThanOrEqualTo(Duration.ofHours(1));
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    /** One page of a launch that names the donor; never picked by the relay (its next attempt is far away). */
    private UUID answer(UUID donor, Instant publishedAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO outbox (id, aggregate_type, aggregate_id, aggregate_version, event_type, exchange, "
                        + "routing_key, payload, trace_context, published_at, next_attempt_at) VALUES (?, 'audience', ?, "
                        + "1, ?, 'yawar.commands', ?, CAST(? AS jsonb), '{}'::jsonb, ?, '2200-01-01T00:00:00Z')")
                .params(id, UUID.randomUUID().toString(), ANSWER, ANSWER,
                        "{\"mode\":\"LAUNCH\",\"total\":1,\"page\":0,\"pages\":1,\"donorIds\":[\"" + donor + "\"]}",
                        publishedAt == null ? null : Timestamp.from(publishedAt))
                .update();
        return id;
    }

    private boolean exists(UUID id) {
        return count("outbox", "id = ?", id) == 1;
    }

    private long rowsNaming(UUID donor) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE payload::text LIKE ? OR aggregate_id = ?")
                .params("%" + donor + "%", donor.toString()).query(Long.class).single();
    }
}
