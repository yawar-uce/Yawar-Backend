package ec.yawar.distribution.application;

import ec.yawar.distribution.application.port.out.RequestEvents;
import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.application.port.out.SagaCommands;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.SagaCommand;
import ec.yawar.distribution.domain.StatusChange;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Stores a request together with the commands it needs and the events that tell its changes: one transaction, the one of
 * the caller (P4).
 */
@Component
class RequestWriter {

    private final RequestRepository requests;
    private final SagaCommands commands;
    private final RequestEvents events;

    RequestWriter(RequestRepository requests, SagaCommands commands, RequestEvents events) {
        this.requests = requests;
        this.commands = commands;
        this.events = events;
    }

    /** @return false when the hospital already used that key; nothing was stored or published then */
    boolean insert(DistributionRequest request, String idempotencyKey) {
        List<StatusChange> changes = request.changes();
        if (!requests.insert(request, idempotencyKey)) {
            return false;
        }
        changes.forEach(change -> events.statusChanged(request, change));
        return true;
    }

    void save(DistributionRequest request) {
        for (SagaCommand command : request.pullCommands()) {
            request.sentAs(command, commands.send(request, command));
        }
        List<StatusChange> changes = request.changes();
        requests.save(request);
        changes.forEach(change -> events.statusChanged(request, change));
    }
}
