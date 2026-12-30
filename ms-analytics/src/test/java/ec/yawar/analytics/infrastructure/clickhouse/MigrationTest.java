package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MigrationTest {

    private static final String TWO = """
            -- the first table
            CREATE TABLE IF NOT EXISTS a (
                id UInt64
            ) ENGINE = MergeTree ORDER BY id;

            -- and a second statement, with a ; inside a text
            ALTER TABLE a ADD COLUMN IF NOT EXISTS note String DEFAULT 'x; y';
            """;

    @Test
    void theFileNameGivesTheVersionAndTheName() {
        Migration migration = Migration.parse("V003__add_things.sql", TWO);

        assertThat(migration.version()).isEqualTo(3);
        assertThat(migration.name()).isEqualTo("add_things");
    }

    @ParameterizedTest
    @ValueSource(strings = {"003__add.sql", "V3_add.sql", "V3__Add Things.sql", "V__x.sql", "V0__zero.sql", "V1__x.txt",
            "../V1__x.sql"})
    void aFileThatIsNotNamedLikeAMigrationIsRefused(String fileName) {
        assertThatThrownBy(() -> Migration.parse(fileName, TWO)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void statementsEndWhereALineEndsInASemicolonAndCommentsAreLeftOut() {
        Migration migration = Migration.parse("V1__two.sql", TWO);

        assertThat(migration.statements()).containsExactly(
                "CREATE TABLE IF NOT EXISTS a (\n    id UInt64\n) ENGINE = MergeTree ORDER BY id",
                "ALTER TABLE a ADD COLUMN IF NOT EXISTS note String DEFAULT 'x; y'");
    }

    @Test
    void theChecksumIgnoresLineEndingsCommentsAndBlankLines() {
        String windows = TWO.replace("\n", "\r\n");
        String commented = "-- one more comment\n\n" + TWO + "\n\n";

        assertThat(Migration.parse("V1__two.sql", TWO).checksum()).matches("[0-9a-f]{64}")
                .isEqualTo(Migration.parse("V1__two.sql", windows).checksum())
                .isEqualTo(Migration.parse("V1__two.sql", commented).checksum());
    }

    @Test
    void theChecksumChangesWithAnyStatement() {
        assertThat(Migration.parse("V1__two.sql", TWO).checksum())
                .isNotEqualTo(Migration.parse("V1__two.sql", TWO.replace("UInt64", "UInt32")).checksum());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   \n\n", "-- only a comment\n", ";\n"})
    void aFileWithoutAStatementIsRefused(String content) {
        assertThatThrownBy(() -> Migration.parse("V1__empty.sql", content)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLastStatementWithoutItsSemicolonIsRefusedInsteadOfLost() {
        assertThatThrownBy(() -> Migration.parse("V1__cut.sql", "CREATE TABLE IF NOT EXISTS a (id UInt64) ENGINE = Memory;\n"
                + "DROP TABLE IF EXISTS b")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("V1__cut.sql");
    }
}
