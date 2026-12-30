package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.DonorId;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/**
 * Lets a test of another package store a blood type as the service does (the cipher is not public): tests that need
 * thousands of donors insert the rows themselves instead of making thousands of requests.
 */
public final class SealedBloodTypes {

    private SealedBloodTypes() {
    }

    public static byte[] seal(ApplicationContext context, UUID donor, BloodType type) {
        return context.getBean(BloodTypeCipher.class).encrypt(new DonorId(donor), type);
    }

    /** Whether the key of the service reads a stored value, as the start-up check of the key does. */
    public static boolean readable(ApplicationContext context, UUID donor, byte[] stored, String storedKeyId) {
        try {
            context.getBean(BloodTypeCipher.class).decrypt(new DonorId(donor), stored, storedKeyId);
            return true;
        } catch (IllegalStateException | IllegalArgumentException e) {
            return false;
        }
    }

    public static String keyId(ApplicationContext context) {
        return context.getBean(BloodTypeCipher.class).keyId();
    }
}
