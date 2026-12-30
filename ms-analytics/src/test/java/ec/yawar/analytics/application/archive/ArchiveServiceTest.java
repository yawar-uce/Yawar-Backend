package ec.yawar.analytics.application.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Now is Saturday 4 March 2090, 10:00 in Guayaquil: February has ended, March has not. */
class ArchiveServiceTest {

    private static final YearMonth FEBRUARY = YearMonth.of(2090, 2);
    private static final YearMonth MARCH = YearMonth.of(2090, 3);

    private final InMemoryArchive.Events events = new InMemoryArchive.Events();
    private final InMemoryArchive.Store store = new InMemoryArchive.Store();

    private ArchiveService serviceAt(String now) {
        return new ArchiveService(events, store, Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
    }

    private ArchiveService service() {
        return serviceAt("2090-03-04T15:00:00Z");
    }

    @Test
    void aMonthThatEndedIsKeptInAFileNamedAfterIt() {
        events.history.put(FEBRUARY, 3L);

        ArchivedMonth archived = service().archive(FEBRUARY);

        assertThat(archived).isEqualTo(new ArchivedMonth(FEBRUARY, "events-2090-02.parquet", 3));
        assertThat(store.kept).containsOnlyKeys("events-2090-02.parquet").containsValue("2090-02=3");
        assertThat(events.files).hasSize(1).allSatisfy(file -> assertThat(Files.exists(file))
                .as("the temporary file is removed").isFalse());
    }

    @Test
    void aMonthThatHasNotEndedInTheNetworkIsNotArchived() {
        events.history.put(MARCH, 5L);
        events.history.put(FEBRUARY, 3L);

        ArchiveException inProgress = catchThrowableOfType(ArchiveException.class, () -> service().archive(MARCH));
        ArchiveException toCome = catchThrowableOfType(ArchiveException.class,
                () -> service().archive(YearMonth.of(2090, 4)));
        // 1 March 03:00 UTC is still 28 February, 22:00, in Guayaquil.
        ArchiveException stillFebruary = catchThrowableOfType(ArchiveException.class,
                () -> serviceAt("2090-03-01T03:00:00Z").archive(FEBRUARY));

        assertThat(inProgress).isNotNull();
        assertThat(inProgress.reason()).isEqualTo(ArchiveException.Reason.MONTH_NOT_OVER);
        assertThat(toCome).isNotNull();
        assertThat(stillFebruary).isNotNull();
        assertThat(stillFebruary.reason()).isEqualTo(ArchiveException.Reason.MONTH_NOT_OVER);
        assertThat(store.kept).isEmpty();
        assertThat(events.exports).isZero();
        assertThat(serviceAt("2090-03-01T05:00:00Z").archive(FEBRUARY).events()).as("midnight in Guayaquil")
                .isEqualTo(3);
    }

    @Test
    void aMonthWithoutEventsWritesNothingAndNeverReplacesTheFileThereWas() {
        events.history.put(FEBRUARY, 3L);
        service().archive(FEBRUARY);
        events.history.clear();

        ArchivedMonth again = service().archive(FEBRUARY);

        assertThat(again).isEqualTo(new ArchivedMonth(FEBRUARY, "events-2090-02.parquet", 0));
        assertThat(store.kept).containsEntry("events-2090-02.parquet", "2090-02=3");
        assertThat(store.saves).isEqualTo(1);
        assertThat(service().archive(YearMonth.of(2090, 1)).events()).isZero();
        assertThat(store.kept).containsOnlyKeys("events-2090-02.parquet");
    }

    @Test
    void archivingAgainReplacesTheFileWithWhatTheHistoryHasNow() {
        events.history.put(FEBRUARY, 3L);
        service().archive(FEBRUARY);
        events.history.put(FEBRUARY, 4L);

        assertThat(service().archive(FEBRUARY).events()).isEqualTo(4);
        assertThat(store.kept).containsEntry("events-2090-02.parquet", "2090-02=4");
    }

    @Test
    void theMonthThatEndedIsArchivedOnceHoweverManyTimesItIsAsked() {
        events.history.put(FEBRUARY, 3L);
        events.history.put(MARCH, 5L);

        assertThat(service().archiveLastMonthOnce())
                .contains(new ArchivedMonth(FEBRUARY, "events-2090-02.parquet", 3));
        assertThat(service().archiveLastMonthOnce()).isEmpty();
        assertThat(serviceAt("2090-03-31T15:00:00Z").archiveLastMonthOnce()).isEmpty();

        assertThat(events.exports).isEqualTo(1);
        assertThat(store.kept).containsOnlyKeys("events-2090-02.parquet");
        assertThat(serviceAt("2090-04-01T05:00:00Z").archiveLastMonthOnce())
                .contains(new ArchivedMonth(MARCH, "events-2090-03.parquet", 5));
    }

    @Test
    void restoringPutsTheEventsOfTheFileBackAndSaysHowManyTheHistoryHas() {
        events.history.put(FEBRUARY, 3L);
        service().archive(FEBRUARY);
        events.history.clear();
        events.files.clear();

        ArchivedMonth restored = service().restore(FEBRUARY);

        assertThat(restored).isEqualTo(new ArchivedMonth(FEBRUARY, "events-2090-02.parquet", 3));
        assertThat(events.history).containsEntry(FEBRUARY, 3L);
        assertThat(events.files).hasSize(1).allSatisfy(file -> assertThat(Files.exists(file))
                .as("the temporary file is removed").isFalse());
    }

    @Test
    void aMonthThatWasNeverArchivedCannotBeRestored() {
        events.history.put(FEBRUARY, 3L);

        ArchiveException missing = catchThrowableOfType(ArchiveException.class, () -> service().restore(FEBRUARY));

        assertThat(missing).isNotNull();
        assertThat(missing.reason()).isEqualTo(ArchiveException.Reason.NOT_ARCHIVED);
        assertThat(events.files).as("nothing was written to the history").isEmpty();
    }
}
