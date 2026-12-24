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

    public static String keyId(ApplicationContext context) {
        return context.getBean(BloodTypeCipher.class).keyId();
    }
}
