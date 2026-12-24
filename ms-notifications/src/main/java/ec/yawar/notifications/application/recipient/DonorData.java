package ec.yawar.notifications.application.recipient;

import java.util.UUID;

/** What is stored about a donor outside {@code recipient}. Each store erases its own when the account is deleted. */
public interface DonorData {

    void erase(UUID donorId);
}
