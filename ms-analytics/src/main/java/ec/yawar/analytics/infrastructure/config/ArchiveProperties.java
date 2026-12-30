package ec.yawar.analytics.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The monthly archive ({@code yawar.analytics.archive}).
 *
 * @param cron    when the month that ended is archived if it is not yet (America/Guayaquil); {@code -} never
 * @param store   where the files are kept: {@code folder} or {@code s3}
 * @param folder  where the files are kept when the store is the folder
 * @param s3      the bucket, when the store is s3
 * @param timeout the longest wait for ClickHouse to write or read one file
 * @param command only in a run of the command: {@code archive} or {@code restore}
 * @param month   only in a run of the command: the month, as {@code 2026-11}
 */
@ConfigurationProperties("yawar.analytics.archive")
public record ArchiveProperties(@DefaultValue("0 30 6 * * *") String cron, @DefaultValue("folder") String store,
        @DefaultValue("./archive") String folder, @DefaultValue S3 s3, @DefaultValue("60s") Duration timeout,
        String command, String month) {

    /**
     * No key is configured: the credentials are those of the environment (the role of the machine in the cluster).
     *
     * @param prefix   put before the name of every file
     * @param endpoint only for an S3 that is not the one of AWS, such as a simulated one; empty otherwise
     */
    public record S3(@DefaultValue("") String bucket, @DefaultValue("") String region,
            @DefaultValue("analytics/") String prefix, @DefaultValue("") String endpoint) {
    }
}
