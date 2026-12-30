package ec.yawar.analytics.infrastructure.clickhouse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One versioned change of the schema: a file {@code V<number>__<name>.sql} with statements that end in a {@code ;} at
 * the end of a line. Lines that start with {@code --} are comments.
 *
 * <p>ClickHouse has no transaction around DDL: a migration can stop half way and is then run again from its first
 * statement. So every statement must be safe to repeat ({@code IF NOT EXISTS}, {@code IF EXISTS}).
 *
 * @param version    its place in the order, from 1, without gaps
 * @param name       what the file name says after the version
 * @param checksum   SHA-256 of its statements: an applied migration must never change
 * @param statements what is sent to ClickHouse, in order
 */
public record Migration(int version, String name, String checksum, List<String> statements) {

    private static final Pattern FILE = Pattern.compile("V(\\d{1,6})__([a-z0-9_]+)\\.sql");

    public Migration {
        statements = List.copyOf(statements);
    }

    public static Migration parse(String fileName, String content) {
        Matcher file = FILE.matcher(fileName);
        if (!file.matches()) {
            throw new IllegalArgumentException("Not a migration file name (V<number>__<name>.sql): " + fileName);
        }
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String raw : content.split("\\R")) {
            String line = raw.stripTrailing();
            if (line.isBlank() || line.stripLeading().startsWith("--")) {
                continue;
            }
            if (line.endsWith(";")) {
                current.append(line, 0, line.length() - 1);
                statements.add(current.toString().strip());
                current.setLength(0);
            } else {
                current.append(line).append('\n');
            }
        }
        if (!current.toString().isBlank()) {
            throw new IllegalArgumentException(fileName + ": the last statement does not end in ';'");
        }
        statements.removeIf(String::isBlank);
        if (statements.isEmpty()) {
            throw new IllegalArgumentException(fileName + ": no statement");
        }
        int version = Integer.parseInt(file.group(1));
        if (version < 1) {
            throw new IllegalArgumentException(fileName + ": versions start at 1");
        }
        return new Migration(version, file.group(2), sha256(String.join(";\n", statements)), statements);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
