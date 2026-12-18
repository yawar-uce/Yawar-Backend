package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.application.port.out.SagaCommands;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.SagaCommand;
import org.springframework.stereotype.Component;

/** Stores a changed request together with the commands it needs: one transaction, the one of the caller (P4). */
@Component
class RequestWriter {

    private final RequestRepository requests;
    private final SagaCommands commands;

    RequestWriter(RequestRepository requests, SagaCommands commands) {
        this.requests = requests;
        this.commands = commands;
    }

    void save(DistributionRequest request) {
        for (SagaCommand command : request.pullCommands()) {
            request.sentAs(command, commands.send(request, command));
        }
        requests.save(request);
    }
}
