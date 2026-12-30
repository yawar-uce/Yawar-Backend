package ec.yawar.analytics.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchiveStore;
import ec.yawar.analytics.infrastructure.archive.FolderArchiveStore;
import ec.yawar.analytics.infrastructure.archive.S3ArchiveStore;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouse;
import ec.yawar.analytics.interfaces.cli.ArchiveCommand;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The archive goes to the folder, and the command exists only in the run that asks for it. */
class ArchiveConfigTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(ArchiveConfig.class)
            .withBean(ClickHouse.class, () -> mock(ClickHouse.class))
            .withBean(ArchiveService.class, () -> mock(ArchiveService.class));

    @Test
    void theFilesGoToTheFolderAndOnlyTheRunThatAsksForItHasTheCommand() {
        context.withPropertyValues("yawar.analytics.archive.folder=/var/lib/yawar/archive").run(started -> {
            assertThat(started).doesNotHaveBean(ArchiveCommand.class);
            assertThat(started.getBean(ArchiveStore.class)).isInstanceOf(FolderArchiveStore.class);
            ArchiveProperties properties = started.getBean(ArchiveProperties.class);
            assertThat(properties.folder()).isEqualTo("/var/lib/yawar/archive");
            assertThat(properties.cron()).isEqualTo("0 30 6 * * *");
            assertThat(properties.timeout()).hasSeconds(60);
        });
        context.withPropertyValues("yawar.analytics.archive.command=restore", "yawar.analytics.archive.month=2090-02")
                .run(started -> assertThat(started).hasSingleBean(ArchiveCommand.class));
        context.withPropertyValues("yawar.analytics.archive.command=archive")
                .run(started -> assertThat(started).as("a month that is missing fails in the run, with its message")
                        .hasSingleBean(ArchiveCommand.class));
    }

    @Test
    void theBucketIsUsedOnlyWhenItIsChosenAndNeedsNoKeyToStart() {
        context.withPropertyValues("yawar.analytics.archive.s3.bucket=yawar-archive",
                "yawar.analytics.archive.s3.region=us-east-1").run(started -> assertThat(started.getBean(
                        ArchiveStore.class)).as("a bucket that is configured but not chosen stays off")
                .isInstanceOf(FolderArchiveStore.class));
        context.withPropertyValues("yawar.analytics.archive.store=s3",
                "yawar.analytics.archive.s3.bucket=yawar-archive", "yawar.analytics.archive.s3.region=us-east-1")
                .run(started -> {
                    assertThat(started).hasNotFailed().hasSingleBean(ArchiveStore.class);
                    assertThat(started.getBean(ArchiveStore.class)).isInstanceOf(S3ArchiveStore.class);
                    ArchiveProperties.S3 s3 = started.getBean(ArchiveProperties.class).s3();
                    assertThat(s3.prefix()).isEqualTo("analytics/");
                    assertThat(s3.endpoint()).isEmpty();
                });
    }

    @Test
    void aBucketWithoutItsNameOrAStoreThatIsNotKnownStopsTheStart() {
        context.withPropertyValues("yawar.analytics.archive.store=s3", "yawar.analytics.archive.s3.region=us-east-1")
                .run(started -> assertThat(started).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("yawar.analytics.archive.s3.bucket"));
        context.withPropertyValues("yawar.analytics.archive.store=s3", "yawar.analytics.archive.s3.bucket=b")
                .run(started -> assertThat(started).hasFailed());
        context.withPropertyValues("yawar.analytics.archive.store=ftp")
                .run(started -> assertThat(started).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("must be folder or s3"));
    }
}
