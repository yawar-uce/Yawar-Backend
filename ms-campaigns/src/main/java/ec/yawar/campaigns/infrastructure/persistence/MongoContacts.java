package ec.yawar.campaigns.infrastructure.persistence;

import ec.yawar.campaigns.application.port.Contacts;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/** The collection {@code contacts}. */
@Repository
class MongoContacts implements Contacts {

    static final String COLLECTION = "contacts";

    MongoContacts(MongoTemplate mongo) {
    }

    @Override
    public Set<String> reserve(Collection<String> donorKeys, UUID launchId, Instant now, Instant freeAt) {
        return Set.of();
    }
}
