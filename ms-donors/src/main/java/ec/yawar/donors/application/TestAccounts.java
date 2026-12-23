package ec.yawar.donors.application;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Recognises the accounts the automated tests create (end-to-end, load) by the domain of their email, so consumers of
 * DonorRegistered can ignore them. Only the yes/no leaves this service. The default, example.test, is a name reserved
 * for tests (RFC 2606, RFC 6761): no real mailbox can have it.
 */
@Component
public class TestAccounts {

    private final Set<String> domains;

    public TestAccounts(@Value("${yawar.donors.test-email-domains:example.test}") List<String> domains) {
        this.domains = domains.stream().map(d -> d.strip().toLowerCase(Locale.ROOT)).filter(d -> !d.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** Whether {@code email} (may be {@code null}) is in one of the test domains; subdomains do not count. */
    public boolean includes(String email) {
        if (email == null) {
            return false;
        }
        int at = email.lastIndexOf('@');
        return at >= 0 && domains.contains(email.substring(at + 1).toLowerCase(Locale.ROOT));
    }
}
