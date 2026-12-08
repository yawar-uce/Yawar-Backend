package ec.yawar.donors.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ContactTest {

    @Test
    void theTelegramUsernameIsStoredWithoutTheAt() {
        assertThat(new Contact(null, "@yawar_donor", null).telegramUsername()).isEqualTo("yawar_donor");
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456", "09 9000 0000", "099-000-000", "+5939900000000000", "phone"})
    void aPhoneThatIsNotOneIsRejected(String phone) {
        assertThatThrownBy(() -> new Contact(phone, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abcd", "1donor", "@_donor", "donor name"})
    void aTelegramUsernameThatIsNotOneIsRejected(String username) {
        assertThatThrownBy(() -> new Contact(null, username, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void itNeverReachesALog() {
        assertThat(new Contact("+593990000000", "yawar_donor", PreferredChannel.EMAIL).toString())
                .doesNotContain("593990000000", "yawar_donor");
    }
}
