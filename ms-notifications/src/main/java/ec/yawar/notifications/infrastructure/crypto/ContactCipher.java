package ec.yawar.notifications.infrastructure.crypto;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Red: not implemented yet. */
@Component
public class ContactCipher {

    ContactCipher(@Value("${yawar.notifications.contact.key:}") String secret,
            @Value("${yawar.notifications.contact.key-id:v1}") String keyId) {
    }

    public byte[] seal(UUID donorId, String field, String text) {
        return text.getBytes();
    }

    public String open(UUID donorId, String field, byte[] stored) {
        return new String(stored);
    }
}
