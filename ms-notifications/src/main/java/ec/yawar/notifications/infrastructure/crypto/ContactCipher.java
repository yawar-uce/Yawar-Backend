package ec.yawar.notifications.infrastructure.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Encryption of the address and the chat of a donor (AES-256-GCM, as {@code BloodTypeCipher} of ms-donors but with a key
 * of its own). A value is stored as {@code length of the key id | key id | IV | ciphertext and tag}. The donor and the
 * name of the field are authenticated data: a value copied to another row or column does not open.
 */
@Component
public class ContactCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MIN_SECRET_LENGTH = 32;

    private final SecretKeySpec key;
    private final String keyId;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    ContactCipher(@Value("${yawar.notifications.contact.key:}") String secret,
            @Value("${yawar.notifications.contact.key-id:v1}") String keyId) {
        this("NOTIFICATIONS_CONTACT_KEY", secret, keyId);
    }

    private ContactCipher(String variable, String secret, String keyId) {
        if (secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException(variable + " must have at least " + MIN_SECRET_LENGTH
                    + " characters");
        }
        this.key = new SecretKeySpec(sha256(secret), "AES");
        this.keyId = keyId;
    }

    /** The one of the restricted retention (ADR-056): whoever has the key of the contacts cannot open those. */
    public static ContactCipher lookback(String secret, String contactKey) {
        if (secret.equals(contactKey)) {
            throw new IllegalStateException("NOTIFICATIONS_LOOKBACK_KEY must not be NOTIFICATIONS_CONTACT_KEY");
        }
        return new ContactCipher("NOTIFICATIONS_LOOKBACK_KEY", secret, "lookback-v1");
    }

    public byte[] seal(UUID donorId, String field, String text) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, donorId, field, iv, text.getBytes(StandardCharsets.UTF_8));
        byte[] id = keyId.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(1 + id.length + IV_BYTES + sealed.length).put((byte) id.length).put(id).put(iv)
                .put(sealed).array();
    }

    public String open(UUID donorId, String field, byte[] stored) {
        ByteBuffer buffer = ByteBuffer.wrap(stored);
        String storedKeyId = new String(take(buffer, buffer.get()), StandardCharsets.UTF_8);
        if (!keyId.equals(storedKeyId)) {
            throw new IllegalStateException("no key with id " + storedKeyId + " to open a stored value");
        }
        byte[] iv = take(buffer, IV_BYTES);
        return new String(run(Cipher.DECRYPT_MODE, donorId, field, iv, take(buffer, buffer.remaining())),
                StandardCharsets.UTF_8);
    }

    private static byte[] take(ByteBuffer buffer, int length) {
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return bytes;
    }

    private byte[] run(int mode, UUID donorId, String field, byte[] iv, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((donorId + "|" + field).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("contact encryption failed: wrong key or altered data", e);
        }
    }

    private static byte[] sha256(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
