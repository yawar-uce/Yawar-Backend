package ec.yawar.analytics.infrastructure.clickhouse;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * ClickHouse over its HTTP interface, with the HTTP client of the JDK: no driver and no JDBC. Values travel as query
 * parameters ({@code {name:Type}} in the statement, never glued into it) and rows as {@code JSONEachRow}.
 *
 * <p>An answer is complete or it is an exception: {@code wait_end_of_query} makes ClickHouse finish the statement
 * before it sends the status, so a failure half way never looks like a short result. An insert that returns was
 * written.
 */
public class ClickHouse {

    private static final Pattern NAME = Pattern.compile("[a-z_][a-z0-9_]*");
    /** Codes of ClickHouse that mean "not now": timeout, too many queries, network, memory limit, read only. */
    private static final Set<Integer> NOT_NOW = Set.of(159, 202, 209, 210, 241, 242);
    private static final int DETAIL = 300;

    private final ClickHouseProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public ClickHouse(ClickHouseProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout()).build();
    }

    /** The rows of a SELECT, one JSON object each, with numbers as numbers and instants in ISO 8601 (UTC). */
    public List<JsonNode> query(String sql, Map<String, String> parameters) {
        String answer = send(Map.of("default_format", "JSONEachRow"), parameters, sql);
        List<JsonNode> rows = new ArrayList<>();
        answer.lines().filter(line -> !line.isBlank()).forEach(line -> rows.add(mapper.readTree(line)));
        return rows;
    }

    /** A statement without rows: DDL, or an INSERT … SELECT. */
    public void execute(String sql, Map<String, String> parameters) {
        send(Map.of(), parameters, sql);
    }

    /** Writes the rows in one INSERT; it returns after ClickHouse confirmed them. The keys are the column names. */
    public void insert(String table, List<? extends JsonNode> rows) {
        if (!NAME.matcher(table).matches()) {
            throw new IllegalArgumentException("Not a table name: " + table);
        }
        if (rows.isEmpty()) {
            return;
        }
        StringBuilder body = new StringBuilder();
        rows.forEach(row -> body.append(mapper.writeValueAsString(row)).append('\n'));
        send(Map.of("query", "INSERT INTO " + table + " FORMAT JSONEachRow"), Map.of(), body.toString());
    }

    /** Whether ClickHouse answers and accepts the account of the service. Never throws. */
    public boolean ping() {
        try {
            return "1".equals(send(Map.of("default_format", "TabSeparated"), Map.of(), "SELECT 1").trim());
        } catch (ClickHouseException e) {
            return false;
        }
    }

    private String send(Map<String, String> options, Map<String, String> parameters, String body) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("database", properties.database());
        query.put("wait_end_of_query", "1");
        query.put("output_format_json_quote_64bit_integers", "0");
        query.put("date_time_output_format", "iso");
        query.put("date_time_input_format", "best_effort");
        query.putAll(options);
        parameters.forEach((name, value) -> query.put("param_" + name, escaped(value)));
        StringBuilder uri = new StringBuilder(properties.url()).append("/?");
        query.forEach((name, value) -> uri.append(URLEncoder.encode(name, StandardCharsets.UTF_8)).append('=')
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8)).append('&'));
        HttpRequest request = HttpRequest.newBuilder(URI.create(uri.substring(0, uri.length() - 1)))
                .timeout(properties.queryTimeout())
                .header("X-ClickHouse-User", properties.user())
                .header("X-ClickHouse-Key", properties.password())
                .header("Content-Type", "text/plain; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new ClickHouseUnavailableException("ClickHouse did not answer (" + e.getClass().getSimpleName() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ClickHouseUnavailableException("Interrupted while waiting for ClickHouse", e);
        }
        if (response.statusCode() == 200) {
            return response.body();
        }
        int code = response.headers().firstValue("X-ClickHouse-Exception-Code").map(ClickHouse::number).orElse(0);
        String detail = "ClickHouse answered " + response.statusCode() + " (code " + code + "): " + firstLine(response.body());
        boolean refused = response.statusCode() == 401 || response.statusCode() == 403;
        if (refused || code == 0 || NOT_NOW.contains(code)) {
            throw new ClickHouseUnavailableException(detail, null);
        }
        throw new ClickHouseQueryException(code, detail);
    }

    /** ClickHouse reads the value of a parameter with escapes, like a tab-separated field: a backslash starts one. */
    private static String escaped(String value) {
        return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String firstLine(String body) {
        String line = body == null ? "" : body.lines().findFirst().orElse("");
        return line.length() > DETAIL ? line.substring(0, DETAIL) : line;
    }
}
