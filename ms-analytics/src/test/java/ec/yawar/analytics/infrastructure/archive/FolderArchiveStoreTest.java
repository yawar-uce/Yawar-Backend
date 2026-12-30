package ec.yawar.analytics.infrastructure.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ec.yawar.analytics.application.archive.ArchiveException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FolderArchiveStoreTest {

    private static final String NAME = "events-2090-02.parquet";

    @TempDir
    Path work;

    private Path file(String name, String content) throws IOException {
        return Files.writeString(work.resolve(name), content);
    }

    @Test
    void whatIsSavedIsLoadedAsItWas() throws IOException {
        FolderArchiveStore store = new FolderArchiveStore(work.resolve("archive"));

        store.save(NAME, file("out.tmp", "PAR1-february-PAR1"));
        Path back = work.resolve("back.tmp");
        boolean found = store.load(NAME, back);

        assertThat(found).isTrue();
        assertThat(back).hasContent("PAR1-february-PAR1");
        assertThat(store.exists(NAME)).isTrue();
        assertThat(work.resolve("archive").resolve(NAME)).as("a plain file with its name in the folder")
                .hasContent("PAR1-february-PAR1");
    }

    @Test
    void theFolderIsCreatedAndNoHalfFileStays() throws IOException {
        Path folder = work.resolve("not").resolve("there").resolve("yet");

        new FolderArchiveStore(folder).save(NAME, file("out.tmp", "february"));

        assertThat(folder).isDirectory();
        try (Stream<Path> files = Files.list(folder)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList()).containsExactly(NAME);
        }
    }

    @Test
    void savingAgainReplacesTheFileAndLoadingReplacesTheTarget() throws IOException {
        FolderArchiveStore store = new FolderArchiveStore(work.resolve("archive"));
        store.save(NAME, file("first.tmp", "first"));

        store.save(NAME, file("second.tmp", "second"));
        Path back = file("back.tmp", "something older and longer");
        boolean found = store.load(NAME, back);

        assertThat(found).isTrue();
        assertThat(back).hasContent("second");
    }

    @Test
    void whatWasNeverSavedIsNotThere() throws IOException {
        FolderArchiveStore store = new FolderArchiveStore(work.resolve("archive"));
        store.save(NAME, file("out.tmp", "february"));
        Path back = work.resolve("back.tmp");

        assertThat(store.exists(NAME)).isTrue();
        assertThat(store.exists("events-2090-01.parquet")).isFalse();
        assertThat(store.load("events-2090-01.parquet", back)).isFalse();
        assertThat(back).doesNotExist();
        assertThat(new FolderArchiveStore(work.resolve("empty")).exists(NAME)).isFalse();
    }

    @Test
    void aNameThatWouldLeaveTheFolderIsRefused() throws IOException {
        FolderArchiveStore store = new FolderArchiveStore(work.resolve("archive"));
        Path outside = file("secret.parquet", "not of the archive");
        Path file = file("out.tmp", "february");

        for (String name : List.of("../secret.parquet", "..", "a/../../secret.parquet", "/etc/passwd",
                "sub/events.parquet", "..\\secret.parquet", "", "Events.parquet")) {
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> store.save(name, file)))
                    .as("save %s", name).isNotNull();
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> store.load(name, file)))
                    .as("load %s", name).isNotNull();
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> store.exists(name)))
                    .as("exists %s", name).isNotNull();
        }
        assertThat(outside).hasContent("not of the archive");
        assertThat(file).hasContent("february");
    }

    @Test
    void aFolderThatCannotBeUsedIsAFailureOfTheStore() throws IOException {
        Path notAFolder = file("taken", "a file where the folder should be");

        ArchiveException failed = catchThrowableOfType(ArchiveException.class,
                () -> new FolderArchiveStore(notAFolder).save(NAME, work.resolve("taken")));

        assertThat(failed).isNotNull();
        assertThat(failed.reason()).isEqualTo(ArchiveException.Reason.STORE_FAILED);
        assertThat(failed.getMessage()).doesNotContain(work.toString());
    }
}
