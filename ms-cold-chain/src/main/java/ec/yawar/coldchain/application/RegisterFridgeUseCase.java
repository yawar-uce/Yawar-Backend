package ec.yawar.coldchain.application;

import ec.yawar.coldchain.application.FridgeRepository.Registration;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.Fridge;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Registers a fridge and links its sensor (HU-13): the sensor id is the fridge id, so there is nothing else to link.
 * The role check is the API's; there is no ownership rule beyond it, because the documents give logistics staff the
 * whole cold chain and no per-site assignment exists in this service.
 */
@Service
public class RegisterFridgeUseCase {

    private final FridgeRepository fridges;

    RegisterFridgeUseCase(FridgeRepository fridges) {
        this.fridges = fridges;
    }

    @Transactional
    public Registration register(String label, UUID locationId, Component component, Double min, Double max,
            boolean demo, String idempotencyKey) {
        return fridges.register(Fridge.register(label, locationId, component, min, max, demo), idempotencyKey);
    }
}
