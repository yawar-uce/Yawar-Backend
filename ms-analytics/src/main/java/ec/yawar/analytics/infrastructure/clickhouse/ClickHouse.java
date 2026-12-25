package ec.yawar.analytics.infrastructure.clickhouse;

import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** ClickHouse over its HTTP interface. */
public class ClickHouse {

    public ClickHouse(ClickHouseProperties properties, ObjectMapper mapper) {
    }

    public List<JsonNode> query(String sql, Map<String, String> parameters) {
        return List.of();
    }

    public void execute(String sql, Map<String, String> parameters) {
    }

    public void insert(String table, List<? extends JsonNode> rows) {
    }

    public boolean ping() {
        return false;
    }
}
