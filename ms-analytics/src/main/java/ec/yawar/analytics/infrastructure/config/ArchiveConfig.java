package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchiveStore;
import ec.yawar.analytics.application.archive.EventArchive;
import ec.yawar.analytics.infrastructure.archive.FolderArchiveStore;
import ec.yawar.analytics.infrastructure.archive.S3ArchiveStore;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouse;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouseEventArchive;
import ec.yawar.analytics.interfaces.cli.ArchiveCommand;
import java.nio.file.Path;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;

/** The monthly archive: where its files go and, only when it is asked for, the command that archives or restores. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ArchiveProperties.class)
class ArchiveConfig {

    @Bean
    EventArchive eventArchive(ClickHouse clickHouse, ArchiveProperties properties) {
        return new ClickHouseEventArchive(clickHouse, properties.timeout());
    }

    /**
     * The folder unless the bucket is chosen. The bucket takes its credentials from the environment, and only when it
     * is first used: nothing here reads or holds a key. A store that is not known stops the start.
     */
    @Bean
    ArchiveStore archiveStore(ArchiveProperties properties) {
        return switch (properties.store()) {
            case "folder" -> new FolderArchiveStore(Path.of(properties.folder()));
            case "s3" -> {
                ArchiveProperties.S3 s3 = properties.s3();
                if (s3.bucket().isBlank() || s3.region().isBlank()) {
                    throw new IllegalStateException("With yawar.analytics.archive.store=s3, "
                            + "yawar.analytics.archive.s3.bucket and yawar.analytics.archive.s3.region are required");
                }
                yield new S3ArchiveStore(s3.region(), s3.endpoint(), DefaultCredentialsProvider.create(), s3.bucket(),
                        s3.prefix());
            }
            default -> throw new IllegalStateException("yawar.analytics.archive.store must be folder or s3");
        };
    }

    /** Exists only in the run of the command: it archives or restores, then closes the application. */
    @Bean
    @ConditionalOnProperty(name = "yawar.analytics.archive.command")
    ArchiveCommand archiveCommand(ArchiveService archive, ArchiveProperties properties,
            ConfigurableApplicationContext context) {
        return new ArchiveCommand(archive, properties.command(), properties.month(),
                () -> System.exit(SpringApplication.exit(context)));
    }
}
