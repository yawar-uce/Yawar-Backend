package ec.yawar.analytics.infrastructure.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The monthly archive ({@code yawar.analytics.archive}).
 *
 * @param cron    when the month that ended is archived if it is not yet (America/Guayaquil); {@code -} never
 * @param folder  where the files are kept when the store is the folder
 * @param timeout the longest wait for ClickHouse to write or read one file
 * @param command only in a run of the command: {@code archive} or {@code restore}
 * @param month   only in a run of the command: the month, as {@code 2026-11}
 */
@ConfigurationProperties("yawar.analytics.archive")
public record ArchiveProperties(@DefaultValue("0 30 6 * * *") String cron, @DefaultValue("./archive") String folder,
        @DefaultValue("60s") Duration timeout, String command, String month) {
}
