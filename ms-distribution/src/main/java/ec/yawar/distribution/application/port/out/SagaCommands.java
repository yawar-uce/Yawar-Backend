package ec.yawar.distribution.application.port.out;

import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.SagaCommand;
import java.util.UUID;

/** Sends the commands of the saga to ms-inventory, in the transaction of the change that needs them. */
public interface SagaCommands {

    /** @return the id of the message, with which its way out can be followed */
    UUID send(DistributionRequest request, SagaCommand command);
}
