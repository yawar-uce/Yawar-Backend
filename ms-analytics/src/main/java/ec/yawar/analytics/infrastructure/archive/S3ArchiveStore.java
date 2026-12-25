package ec.yawar.analytics.infrastructure.archive;

import ec.yawar.analytics.application.archive.ArchiveException;
import ec.yawar.analytics.application.archive.ArchiveStore;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.regex.Pattern;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * The archive files in a bucket of Amazon S3, one object per file under a prefix. Off unless the store is set to
 * {@code s3}: local work uses the folder.
 *
 * <p>It never holds a key: the credentials are whatever the provider gives (in the cluster, the role of the machine).
 * The SDK retries what can be retried; every call has a limit of time. An address other than that of AWS is only for
 * a simulated S3, and is asked with path-style requests.
 */
public class S3ArchiveStore implements ArchiveStore, AutoCloseable {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9.-]{0,99}");

    private final S3Client s3;
    private final String bucket;
    private final String prefix;

    /**
     * @param endpoint null or blank for Amazon S3
     * @param prefix   put before every name, with a slash after it; null or blank for none
     */
    public S3ArchiveStore(String region, String endpoint, AwsCredentialsProvider credentials, String bucket,
            String prefix) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(Duration.ofSeconds(2))
                        .socketTimeout(Duration.ofSeconds(30)))
                .overrideConfiguration(calls -> calls.apiCallAttemptTimeout(Duration.ofSeconds(60))
                        .apiCallTimeout(Duration.ofSeconds(150)));
        if (endpoint != null && !endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        }
        this.s3 = builder.build();
        this.bucket = bucket;
        String folder = prefix == null ? "" : prefix.strip();
        this.prefix = folder.isEmpty() || folder.endsWith("/") ? folder : folder + "/";
    }

    @Override
    public void save(String name, Path file) {
        String key = key(name);
        try {
            s3.putObject(request -> request.bucket(bucket).key(key), RequestBody.fromFile(file));
        } catch (SdkException e) {
            throw failed("save", name, e);
        }
    }

    @Override
    public boolean load(String name, Path target) {
        String key = key(name);
        try (InputStream object = s3.getObject(request -> request.bucket(bucket).key(key))) {
            Files.copy(object, target, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (SdkException | IOException e) {
            throw failed("load", name, e);
        }
    }

    @Override
    public boolean exists(String name) {
        String key = key(name);
        try {
            s3.headObject(request -> request.bucket(bucket).key(key));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw failed("look for", name, e);
        } catch (SdkException e) {
            throw failed("look for", name, e);
        }
    }

    @Override
    public void close() {
        s3.close();
    }

    private String key(String name) {
        if (name == null || !NAME.matcher(name).matches() || name.contains("..")) {
            throw new IllegalArgumentException("Not the name of an archive file");
        }
        return prefix + name;
    }

    /** The message of the SDK can carry the address and the request: only the kind of failure is said. */
    private static ArchiveException failed(String what, String name, Exception e) {
        return new ArchiveException(ArchiveException.Reason.STORE_FAILED,
                "Could not " + what + " " + name + " in the bucket (" + e.getClass().getSimpleName() + ")", e);
    }
}
