package ec.yawar.analytics.infrastructure.clickhouse;

import java.util.List;

/** One versioned change of the schema. */
public record Migration(int version, String name, String checksum, List<String> statements) {

    public static Migration parse(String fileName, String content) {
        return new Migration(0, "", "", List.of());
    }
}
