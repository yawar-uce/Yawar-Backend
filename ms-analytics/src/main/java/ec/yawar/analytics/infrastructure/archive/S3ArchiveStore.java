package ec.yawar.analytics.infrastructure.archive;

import ec.yawar.analytics.application.archive.ArchiveStore;
import java.nio.file.Path;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;

/** The archive files in a bucket of Amazon S3. */
public class S3ArchiveStore implements ArchiveStore, AutoCloseable {

    public S3ArchiveStore(String region, String endpoint, AwsCredentialsProvider credentials, String bucket,
            String prefix) {
    }

    @Override
    public void save(String name, Path file) {
    }

    @Override
    public boolean load(String name, Path target) {
        return false;
    }

    @Override
    public boolean exists(String name) {
        return false;
    }

    @Override
    public void close() {
    }
}
