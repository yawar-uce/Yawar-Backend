package ec.yawar.coldchain.infrastructure.config;

import ec.yawar.coldchain.application.DashboardSettings;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the dashboard to {@code yawar.coldchain.dashboard.*} (YAW-244) and tells the OpenAPI document which of its fields
 * can be null.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DashboardConfig.DashboardProperties.class)
class DashboardConfig {

    /**
     * @param staleAfter how old the last reading of a fridge may be before the sensor counts as silent (RF-31); between
     *                   10 s and 1 day
     */
    @ConfigurationProperties("yawar.coldchain.dashboard")
    record DashboardProperties(Duration staleAfter) {
    }

    @Bean
    DashboardSettings dashboardSettings(DashboardProperties p) {
        return new DashboardSettings(p.staleAfter());
    }

    /**
     * The fields the API serialises as {@code null} (the records keep their nulls, see {@code FridgeDashboardController}).
     * OpenAPI 3.1 has no {@code nullable}: a scalar is {@code type: [string, 'null']} and an object is
     * {@code oneOf: [{$ref}, {type: 'null'}]}. A generated client, or a validator, would otherwise reject a response
     * that is correct. Keyed by schema name, then property names.
     */
    static final Map<String, List<String>> NULLABLE = Map.of(
            "FridgeDashboardItem", List.of("lastReading", "openExcursion"),
            "OpenExcursion", List.of("exceededAt"),
            "ExcursionItem", List.of("endedAt", "exceededAt"));

    @Bean
    OpenApiCustomizer nullableFields() {
        return openApi -> NULLABLE.forEach((schemaName, properties) -> {
            Schema<?> schema = openApi.getComponents().getSchemas().get(schemaName);
            if (schema == null) {
                throw new IllegalStateException("DashboardConfig.NULLABLE names the unknown schema " + schemaName);
            }
            for (String property : properties) {
                @SuppressWarnings("unchecked")
                Map<String, Schema> all = schema.getProperties();
                Schema<?> declared = all == null ? null : all.get(property);
                if (declared == null) {
                    throw new IllegalStateException("DashboardConfig.NULLABLE names the unknown property " + schemaName
                            + "." + property);
                }
                all.put(property, nullable(declared));
            }
        });
    }

    private static Schema<?> nullable(Schema<?> declared) {
        if (declared.get$ref() != null) {
            Schema<Object> wrapper = new JsonSchema();
            wrapper.setDescription(declared.getDescription());
            Schema<Object> target = new JsonSchema();
            target.set$ref(declared.get$ref());
            Schema<Object> nothing = new JsonSchema();
            nothing.setTypes(Set.of("null"));
            wrapper.setOneOf(List.of(target, nothing));
            return wrapper;
        }
        Set<String> types = new LinkedHashSet<>();
        if (declared.getTypes() != null) {
            types.addAll(declared.getTypes());
        } else if (declared.getType() != null) {
            types.add(declared.getType());
        }
        types.add("null");
        declared.setTypes(types);
        return declared;
    }
}
