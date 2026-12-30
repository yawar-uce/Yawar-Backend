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
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Repository;

/**
 * The collection {@code appointments}, clustered by {@code _id}. It holds two kinds of document, and no date in either:
 * <ul>
 * <li>one per appointment of an invited donor that is followed: its id is the keyed hash of the appointment, with the
 * key of the donor, its state, the versions that order its events, and the invitation it counts for or else the
 * campaign it is found by when that one is old;</li>
 * <li>the anonymous tally left of one that counted, once its donor is forgotten or its campaign is old: a random id,
 * the state, the invitation and the campaign. It has no {@code version}: nothing follows it any more.</li>
 * </ul>
 */
@Repository
class MongoAppointments implements Appointments, InitializingBean {

    static final String COLLECTION = "appointments";

    private static final int NAMESPACE_EXISTS = 48;

    private final MongoTemplate mongo;

    /** @param cleaned asked for only so that what was stored before is cleaned first */
    MongoAppointments(MongoTemplate mongo, StoredDataMigration cleaned) {
        this.mongo = mongo;
    }

    @Override
    public void afterPropertiesSet() {
        prepare(mongo);
    }

    /** The collection, clustered, and its indexes. Safe to repeat. */
    static void prepare(MongoTemplate mongo) {
        createClustered(mongo, COLLECTION);
        mongo.indexOps(COLLECTION).createIndex(new Index().on("campaignId", Sort.Direction.ASC)
                .on("state", Sort.Direction.ASC).sparse().named("ix_appointment_campaign_state"));
        mongo.indexOps(COLLECTION).createIndex(new Index().on("donorKey", Sort.Direction.ASC).sparse()
                .named("ix_appointment_donor"));
        mongo.indexOps(COLLECTION).createIndex(new Index().on("relatedCampaignId", Sort.Direction.ASC).sparse()
                .named("ix_appointment_related_campaign"));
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
        String related = stored.getString("relatedCampaignId");
        return Optional.of(new Followed(track, invitationId == null ? null
                : new Attribution(UUID.fromString(invitationId), UUID.fromString(stored.getString("campaignId"))),
                stored.getString("donorKey"), related == null ? null : UUID.fromString(related)));
    }

    @Override
    public void save(Followed appointment) {
        AppointmentTrack track = appointment.track();
        Document document = new Document("_id", track.key()).append("version", track.version())
                .append("state", track.state().name()).append("donorKey", appointment.donorKey());
        if (track.bookedVersion() != null) {
            document.append("bookedVersion", track.bookedVersion());
        }
        if (appointment.attribution() != null) {
            document.append("invitationId", appointment.attribution().invitationId().toString())
                    .append("campaignId", appointment.attribution().campaignId().toString());
        } else if (appointment.relatedCampaignId() != null) {
            document.append("relatedCampaignId", appointment.relatedCampaignId().toString());
        }
        mongo.save(document, COLLECTION);
    }

    @Override
    public void forgetDonor(String donorKey) {
        forget(where("donorKey").is(donorKey));
    }

    @Override
    public void forgetCampaign(UUID campaignId) {
        String campaign = campaignId.toString();
        // Only what is still followed: a tally has no version, and replacing it again would only change its id.
        forget(new Criteria().andOperator(where("version").exists(true), new Criteria()
                .orOperator(where("campaignId").is(campaign), where("relatedCampaignId").is(campaign))));
    }

    /** Runs inside the transaction of the caller, so a document is never counted twice nor lost. */
    private void forget(Criteria whose) {
        for (Document followed : mongo.find(query(whose), Document.class, COLLECTION)) {
            if (counts(followed)) {
                mongo.insert(tally(followed), COLLECTION);
            }
            mongo.remove(query(where("_id").is(followed.getString("_id"))), COLLECTION);
        }
    }

    /** Whether a followed appointment is in the totals of a campaign: attributed, and booked or donated. */
    static boolean counts(Document followed) {
        String state = followed.getString("state");
        return followed.getString("invitationId") != null && (AppointmentTrack.State.BOOKED.name().equals(state)
                || AppointmentTrack.State.DONATED.name().equals(state));
    }

    /** What is left of one that counts: nothing that says which appointment it was, nor whose. */
    static Document tally(Document followed) {
        return new Document("_id", UUID.randomUUID().toString())
                .append("state", followed.getString("state"))
                .append("invitationId", followed.getString("invitationId"))
                .append("campaignId", followed.getString("campaignId"));
    }
}
