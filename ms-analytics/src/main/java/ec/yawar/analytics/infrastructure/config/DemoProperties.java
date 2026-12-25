package ec.yawar.analytics.infrastructure.config;

import ec.yawar.analytics.application.demo.DemoSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The fictitious data ({@code yawar.analytics.demo}).
 *
 * @param seed     the seed of the generator
 * @param generate true only in the run of the command that generates the data: the service then writes them and stops
 */
@ConfigurationProperties("yawar.analytics.demo")
public record DemoProperties(@DefaultValue("20260101") long seed, @DefaultValue("false") boolean generate)
        implements DemoSettings {
}
