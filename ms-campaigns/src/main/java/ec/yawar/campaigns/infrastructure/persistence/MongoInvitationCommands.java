package ec.yawar.campaigns.infrastructure.persistence;

import ec.yawar.campaigns.application.port.InvitationCommands;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/** The commands of the invitations in the collection {@code outbox} of the platform. */
@Repository
class MongoInvitationCommands implements InvitationCommands {

    MongoInvitationCommands(MongoTemplate mongo) {
    }

    @Override
    public int withdraw(UUID campaignId, UUID launchId, Instant now) {
        return 0;
    }
}
