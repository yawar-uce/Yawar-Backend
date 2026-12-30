package ec.yawar.campaigns.infrastructure.persistence;

import ec.yawar.campaigns.application.port.Invitations;
import java.util.List;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/** The collections {@code invitations} and {@code launch_pages}. */
@Repository
class MongoInvitations implements Invitations {

    static final String COLLECTION = "invitations";
    static final String PAGES = "launch_pages";

    MongoInvitations(MongoTemplate mongo) {
    }

    @Override
    public boolean seen(UUID launchId, int page) {
        return false;
    }

    @Override
    public void add(Page page, List<Invitation> invitations) {
    }

    @Override
    public Progress progress(UUID launchId) {
        return new Progress(0, 0, 0);
    }
}
