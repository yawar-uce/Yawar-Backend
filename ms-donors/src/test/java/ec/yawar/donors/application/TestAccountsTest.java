package ec.yawar.donors.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class TestAccountsTest {

    private final TestAccounts accounts = new TestAccounts(List.of("example.test", " Load.Example.Test "));

    @ParameterizedTest
    @ValueSource(strings = {"e2e-donor-1@example.test", "load-donor-2@EXAMPLE.test", "x@load.example.test"})
    void emailsOfTheConfiguredDomainsAreTestAccounts(String email) {
        assertThat(accounts.includes(email)).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "ana@yawar.example", "ana@notexample.test", "ana@sub.example.test",
            "ana@example.test.org", "example.test", "ana@example.test@yawar.example"})
    void anyOtherEmailIsNot(String email) {
        assertThat(accounts.includes(email)).isFalse();
    }

    @Test
    void anEmptyListMarksNobody() {
        assertThat(new TestAccounts(List.of("")).includes("ana@")).isFalse();
    }
}
