package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.archive.ArchiveStore;
import ec.yawar.analytics.application.archive.EventArchive;
import ec.yawar.analytics.infrastructure.archive.FolderArchiveStore;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouse;
import ec.yawar.analytics.infrastructure.clickhouse.ClickHouseEventArchive;
import java.nio.file.Path;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The monthly archive: where its files go. */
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
}
