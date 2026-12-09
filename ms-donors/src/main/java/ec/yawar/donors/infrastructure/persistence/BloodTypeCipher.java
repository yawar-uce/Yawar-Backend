package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.DonorId;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Field encryption of the blood type and of the values kept in the profile audit (RNF-02): AES-256-GCM, stored as {@code IV || ciphertext || tag} next to the id of
 * the key. The donor id is authenticated data, so a ciphertext copied to another row does not decrypt. The key is
 * derived (SHA-256) from a secret of the environment ({@code DONORS_BLOOD_TYPE_KEY}, a Kubernetes Secret).
 */
@Component
class BloodTypeCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MIN_SECRET_LENGTH = 32;

    private final SecretKeySpec key;
    private final String keyId;
    private final SecureRandom random = new SecureRandom();

    BloodTypeCipher(@Value("${yawar.donors.blood-type.key}") String secret,
                    @Value("${yawar.donors.blood-type.key-id:v1}") String keyId) {
        if (secret == null || secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException(
                    "DONORS_BLOOD_TYPE_KEY must have at least " + MIN_SECRET_LENGTH + " characters");
        }
        this.key = new SecretKeySpec(sha256(secret), "AES");
        this.keyId = keyId;
    }

    String keyId() {
        return keyId;
    }

    byte[] encrypt(DonorId owner, BloodType type) {
        // Padded to one length: the size of the ciphertext must not tell AB apart from the other groups.
        return seal(owner, String.format("%-3s", type.label()));
    }

    /** Any other sensitive text of the same donor. Short values are padded, so their length says nothing either. */
    byte[] seal(DonorId owner, String text) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] plain = String.format("%-3s", text).getBytes(StandardCharsets.UTF_8);
        byte[] sealed = run(Cipher.ENCRYPT_MODE, owner, iv, plain);
        byte[] stored = Arrays.copyOf(iv, IV_BYTES + sealed.length);
        System.arraycopy(sealed, 0, stored, IV_BYTES, sealed.length);
        return stored;
    }

    BloodType decrypt(DonorId owner, byte[] stored, String storedKeyId) {
        return BloodType.fromLabel(open(owner, stored, storedKeyId));
    }

    String open(DonorId owner, byte[] stored, String storedKeyId) {
        if (!keyId.equals(storedKeyId)) {
            throw new IllegalStateException("no key with id " + storedKeyId + " to decrypt a stored value");
        }
        byte[] plain = run(Cipher.DECRYPT_MODE, owner, Arrays.copyOf(stored, IV_BYTES),
                Arrays.copyOfRange(stored, IV_BYTES, stored.length));
        return new String(plain, StandardCharsets.UTF_8).strip();
    }

    private byte[] run(int mode, DonorId owner, byte[] iv, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(owner.value().toString().getBytes(StandardCharsets.US_ASCII));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("blood type encryption failed: wrong key or altered data", e);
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
