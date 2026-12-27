package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.mongodb.MongoCommandException;
import com.mongodb.client.model.ClusteredIndexOptions;
import com.mongodb.client.model.CreateCollectionOptions;
import ec.yawar.campaigns.application.port.Appointments;
import ec.yawar.campaigns.domain.AppointmentTrack;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Repository;

/**
 * The collection {@code appointments}: one document per appointment of an invited donor, whose id is the keyed hash of
 * the appointment. It holds no id of ms-appointments, no key of a donor and no date: only its state, the versions that
 * order its events and the invitation it counts for.
 */
@Repository
class MongoAppointments implements Appointments, InitializingBean {

    static final String COLLECTION = "appointments";

    private static final int NAMESPACE_EXISTS = 48;

    private final MongoTemplate mongo;

    MongoAppointments(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void afterPropertiesSet() {
        createClustered(mongo, COLLECTION);
        mongo.indexOps(COLLECTION).createIndex(new Index().on("campaignId", Sort.Direction.ASC)
                .on("state", Sort.Direction.ASC).sparse().named("ix_appointment_campaign_state"));
    }

    /**
     * A clustered collection stores its documents by {@code _id}, a keyed hash, so not even the natural order says which
     * event arrived first. It has to be created as one: an insert or an index would create an ordinary collection.
     */
    static void createClustered(MongoTemplate mongo, String name) {
        if (mongo.collectionExists(name)) {
            return;
        }
        try {
            mongo.getDb().createCollection(name, new CreateCollectionOptions()
                    .clusteredIndexOptions(new ClusteredIndexOptions(new Document("_id", 1), true)));
        } catch (MongoCommandException e) {
            if (e.getErrorCode() != NAMESPACE_EXISTS) {
                throw e;
            }
        }
    }

    @Override
    public Optional<Followed> find(String key) {
        Document stored = mongo.findOne(query(where("_id").is(key)), Document.class, COLLECTION);
        if (stored == null) {
            return Optional.empty();
        }
        AppointmentTrack track = new AppointmentTrack(key, stored.getLong("bookedVersion"),
                stored.getLong("version"), AppointmentTrack.State.valueOf(stored.getString("state")));
        String invitationId = stored.getString("invitationId");
        return Optional.of(new Followed(track, invitationId == null ? null
                : new Attribution(UUID.fromString(invitationId), UUID.fromString(stored.getString("campaignId")))));
    }

    @Override
    public void save(Followed appointment) {
        AppointmentTrack track = appointment.track();
        Document document = new Document("_id", track.key()).append("version", track.version())
                .append("state", track.state().name());
        if (track.bookedVersion() != null) {
            document.append("bookedVersion", track.bookedVersion());
        }
        if (appointment.attribution() != null) {
            document.append("invitationId", appointment.attribution().invitationId().toString())
                    .append("campaignId", appointment.attribution().campaignId().toString());
        }
        mongo.save(document, COLLECTION);
    }
}
