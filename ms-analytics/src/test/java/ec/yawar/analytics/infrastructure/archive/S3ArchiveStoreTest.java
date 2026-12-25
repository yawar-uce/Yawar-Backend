package ec.yawar.analytics.infrastructure.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ec.yawar.analytics.application.archive.ArchiveException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

/** The S3 store against a simulated S3 on this machine, with a made-up key: no account, no network. */
class S3ArchiveStoreTest {

    private static final String NAME = "events-2090-02.parquet";
    private static final String OBJECT = "/yawar-archive/analytics/" + NAME;

    @TempDir
    Path work;

    private FakeS3 s3;
    private S3ArchiveStore store;

    @BeforeEach
    void aSimulatedBucket() throws IOException {
        s3 = new FakeS3();
        store = store(s3.endpoint(), "analytics/");
    }

    @AfterEach
    void stop() {
        store.close();
        s3.close();
    }

    private S3ArchiveStore store(String endpoint, String prefix) {
        return new S3ArchiveStore("us-east-1", endpoint,
                StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")), "yawar-archive", prefix);
    }

    private Path file(String name, byte[] content) throws IOException {
        return Files.write(work.resolve(name), content);
    }

    @Test
    void aFileIsSavedAsOneObjectUnderThePrefixWithASignedRequest() throws IOException {
        store.save(NAME, file("out.tmp", "PAR1-february-PAR1".getBytes(StandardCharsets.UTF_8)));

        assertThat(s3.objects).containsOnlyKeys(OBJECT);
        assertThat(new String(s3.objects.get(OBJECT), StandardCharsets.UTF_8)).isEqualTo("PAR1-february-PAR1");
        assertThat(s3.requests).containsExactly("PUT " + OBJECT);
        assertThat(s3.authorizations).hasSize(1).allSatisfy(authorization -> assertThat(authorization)
                .startsWith("AWS4-HMAC-SHA256 Credential=test/").contains("/us-east-1/s3/aws4_request"));
    }

    @Test
    void whatIsSavedIsLoadedAsItWasHoweverLarge() throws IOException {
        byte[] large = new byte[3 * 1024 * 1024 + 17];
        new Random(2090).nextBytes(large);
        store.save(NAME, file("out.tmp", large));
        Path back = file("back.tmp", "something older".getBytes(StandardCharsets.UTF_8));

        boolean found = store.load(NAME, back);

        assertThat(found).isTrue();
        assertThat(s3.objects.get(OBJECT)).as("what the bucket received").isEqualTo(large);
        assertThat(Files.readAllBytes(back)).as("what came back").isEqualTo(large);
        assertThat(store.exists(NAME)).isTrue();
    }

    @Test
    void whatWasNeverSavedIsNotThereAndTheTargetIsNotTouched() throws IOException {
        store.save(NAME, file("out.tmp", new byte[] {1, 2, 3}));
        Path back = work.resolve("back.tmp");

        assertThat(store.exists(NAME)).isTrue();
        assertThat(store.exists("events-2090-01.parquet")).isFalse();
        assertThat(store.load("events-2090-01.parquet", back)).isFalse();
        assertThat(back).doesNotExist();
    }

    @Test
    void thePrefixIsAFolderOfTheBucketWithOrWithoutItsSlash() throws IOException {
        Path file = file("out.tmp", new byte[] {1});
        try (S3ArchiveStore noSlash = store(s3.endpoint(), "qa/analytics");
                S3ArchiveStore none = store(s3.endpoint(), " ")) {
            noSlash.save(NAME, file);
            none.save(NAME, file);
        }

        assertThat(s3.objects).containsOnlyKeys("/yawar-archive/qa/analytics/" + NAME, "/yawar-archive/" + NAME);
    }

    @Test
    void aNameThatIsNotAPlainFileNameNeverReachesTheBucket() throws IOException {
        Path file = file("out.tmp", new byte[] {1});

        for (String name : List.of("../other-bucket/x", "a/b.parquet", "", "..", "Events.parquet", "x?acl")) {
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> store.save(name, file)))
                    .as("save %s", name).isNotNull();
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> store.load(name, file)))
                    .as("load %s", name).isNotNull();
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> store.exists(name)))
                    .as("exists %s", name).isNotNull();
        }
        assertThat(s3.requests).isEmpty();
    }

    @Test
    void aBucketThatRefusesOrFailsIsAFailureOfTheStoreThatDoesNotTellTheAddress() throws IOException {
        Path file = file("out.tmp", new byte[] {1});
        store.save(NAME, file);

        for (int status : List.of(403, 500)) {
            s3.failWith = status;
            ArchiveException saving = catchThrowableOfType(ArchiveException.class, () -> store.save(NAME, file));
            ArchiveException loading = catchThrowableOfType(ArchiveException.class,
                    () -> store.load(NAME, work.resolve("back.tmp")));
            ArchiveException looking = catchThrowableOfType(ArchiveException.class, () -> store.exists(NAME));

            assertThat(List.of(String.valueOf(saving), String.valueOf(loading), String.valueOf(looking)))
                    .as("status %d", status).doesNotContain("null");
            for (ArchiveException failed : List.of(saving, loading, looking)) {
                assertThat(failed.reason()).isEqualTo(ArchiveException.Reason.STORE_FAILED);
                assertThat(failed.getMessage()).doesNotContain("127.0.0.1").doesNotContain("yawar-archive");
            }
        }
    }

    @Test
    void aBucketThatCannotBeReachedIsAFailureOfTheStore() throws IOException {
        Path file = file("out.tmp", new byte[] {1});
        String nobody = s3.endpoint();
        s3.close();

        try (S3ArchiveStore unreachable = store(nobody, "analytics/")) {
            ArchiveException failed = catchThrowableOfType(ArchiveException.class,
                    () -> unreachable.save(NAME, file));

            assertThat(failed).isNotNull();
            assertThat(failed.reason()).isEqualTo(ArchiveException.Reason.STORE_FAILED);
        }
    }
}
