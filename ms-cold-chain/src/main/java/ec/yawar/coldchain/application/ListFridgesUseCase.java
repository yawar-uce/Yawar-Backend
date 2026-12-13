package ec.yawar.coldchain.application;

import ec.yawar.coldchain.application.FridgeRepository.FridgePage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The fridges with their latest reading. The status and the open excursion of the dashboard belong to YAW-244 and are
 * not here.
 */
@Service
public class ListFridgesUseCase {

    public static final int MAX_PAGE_SIZE = 50;

    private final FridgeRepository fridges;

    ListFridgesUseCase(FridgeRepository fridges) {
        this.fridges = fridges;
    }

    @Transactional(readOnly = true)
    public FridgePage list(int page, int size) {
        return fridges.list(page, Math.min(size, MAX_PAGE_SIZE));
    }
}
