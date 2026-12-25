package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchiveStore;
import ec.yawar.analytics.application.archive.EventArchive;
import ec.yawar.analytics.infrastructure.archive.FolderArchiveStore;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouse;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouseEventArchive;
import ec.yawar.analytics.interfaces.cli.ArchiveCommand;
import java.nio.file.Path;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The monthly archive: where its files go and, only when it is asked for, the command that archives or restores. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ArchiveProperties.class)
class ArchiveConfig {

    @Bean
    EventArchive eventArchive(ClickHouse clickHouse, ArchiveProperties properties) {
        return new ClickHouseEventArchive(clickHouse, properties.timeout());
    }

    /** The folder, unless another store is configured. */
    @Bean
    @ConditionalOnMissingBean(ArchiveStore.class)
    ArchiveStore folderArchiveStore(ArchiveProperties properties) {
        return new FolderArchiveStore(Path.of(properties.folder()));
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
