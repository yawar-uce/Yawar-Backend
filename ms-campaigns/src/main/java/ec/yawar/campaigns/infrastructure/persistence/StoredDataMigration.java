package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import ec.yawar.campaigns.domain.AppointmentTrack;
import ec.yawar.campaigns.domain.InvitationState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cleans what a database holds from before YAW-430, when the service starts and before any message is consumed (the
 * repositories of both collections depend on this bean, and the listeners only start once every bean is ready):
 * <ul>
 * <li>{@code appointments} was an ordinary collection whose documents kept {@code bookedAt}, the instant of the
 * booking, which next to the ledger said whose appointment it was. Its documents are copied without it into a
 * clustered collection that then takes its place. One that counts for a campaign is decided for good
 * ({@link AppointmentTrack#DECIDED_BEFORE}) and gets the key of its donor from its invitation; when the donor was
 * already forgotten only the tally is left, as forgetting leaves it. One that counted for no campaign is dropped: it
 * has no handle to be erased by later. An event that was on its way during the upgrade may so miss an older
 * cancellation; nothing else is lost.</li>
 * <li>an invitation had the id it travels with as {@code _id} and kept {@code endedAt}, the instant of its outcome.
 * Each one gets a private random id, keeps the travelling one as {@code publicId} only while its outcome may still
 * arrive, and loses {@code endedAt}; the appointments that referred to it follow.</li>
 * </ul>
 * Every step can be interrupted and repeated, and a database that is already clean is left as it is. It is meant for
 * one instance at a time: start one replica first when upgrading.
 */
@Component
public class StoredDataMigration implements InitializingBean {

    static final String MOVING = MongoAppointments.COLLECTION + "_clustered";
    private static final int BATCH = 200;
    private static final Set<String> STILL_AWAITED =
            Set.of(InvitationState.PENDING.name(), InvitationState.CANCELLED.name());

    private static final Logger log = LoggerFactory.getLogger(StoredDataMigration.class);

    private final MongoTemplate mongo;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration idRetention;

    StoredDataMigration(MongoTemplate mongo, PlatformTransactionManager transactionManager, Clock clock,
                        @Value("${yawar.campaigns.invitations.id-retention:PT24H}") Duration idRetention) {
        this.mongo = mongo;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.idRetention = idRetention;
    }

    @Override
    public void afterPropertiesSet() {
        run();
    }

    public void run() {
        int appointments = moveAppointments();
        int invitations = rekeyInvitations();
        if (appointments > 0 || invitations > 0) {
            // How many only: neither an appointment nor an invitation is written to a log.
            log.info("Cleaned what was stored before YAW-430: {} appointment(s), {} invitation(s)", appointments,
                    invitations);
        }
    }

    /** @return documents of the old collection, or 0 when there was nothing to move */
    private int moveAppointments() {
        if (!mongo.collectionExists(MongoAppointments.COLLECTION) || clustered(MongoAppointments.COLLECTION)) {
            return 0;
        }
        // What an interrupted run left is built again from the old collection, which is whole until the swap.
        mongo.dropCollection(MOVING);
        MongoAppointments.createClustered(mongo, MOVING);
        int moved = 0;
        for (Document old : mongo.getCollection(MongoAppointments.COLLECTION).find()) {
            moved++;
            String invitationId = old.getString("invitationId");
            if (invitationId == null) {
                continue;
            }
            Document invitation = mongo.findOne(query(where("_id").is(invitationId)), Document.class,
                    MongoInvitations.COLLECTION);
            String donorKey = invitation == null ? null : invitation.getString("donorKey");
            if (donorKey == null) {
                if (MongoAppointments.counts(old)) {
                    mongo.insert(MongoAppointments.tally(old), MOVING);
                }
                continue;
            }
            Document clean = new Document("_id", old.getString("_id")).append("version", old.getLong("version"))
                    .append("state", old.getString("state")).append("donorKey", donorKey)
                    .append("invitationId", invitationId).append("campaignId", old.getString("campaignId"));
            if (old.containsKey("bookedAt")) {
                clean.append("bookedVersion", AppointmentTrack.DECIDED_BEFORE);
            }
            mongo.insert(clean, MOVING);
        }
        mongo.getCollection(MOVING).renameCollection(
                new com.mongodb.MongoNamespace(mongo.getDb().getName(), MongoAppointments.COLLECTION),
                new com.mongodb.client.model.RenameCollectionOptions().dropTarget(true));
        MongoAppointments.prepare(mongo);
        return moved;
    }

    private boolean clustered(String collection) {
        Document info = mongo.getDb().listCollections().filter(new Document("name", collection)).first();
        Document options = info == null ? null : info.get("options", Document.class);
        return options != null && options.containsKey("clusteredIndex");
    }

    /** @return invitations that got an id of their own */
    private int rekeyInvitations() {
        Instant young = clock.instant().minus(idRetention);
        int rekeyed = 0;
        while (true) {
            List<Document> batch = mongo.find(query(where("publicId").exists(false)).limit(BATCH), Document.class,
                    MongoInvitations.COLLECTION);
            if (batch.isEmpty()) {
                return rekeyed;
            }
            // One transaction per batch: an invitation is never lost between its two ids.
            transaction.executeWithoutResult(status -> batch.forEach(old -> rekey(old, young)));
            rekeyed += batch.size();
        }
    }

    private void rekey(Document old, Instant young) {
        String travelling = old.getString("_id");
        String own = UUID.randomUUID().toString();
        boolean awaited = STILL_AWAITED.contains(old.getString("state")) && old.getDate("createdAt") != null
                && old.getDate("createdAt").toInstant().isAfter(young);
        Document invitation = new Document(old);
        invitation.put("_id", own);
        invitation.put("publicId", awaited ? travelling : null);
        invitation.remove("endedAt");
        mongo.remove(query(where("_id").is(travelling)), MongoInvitations.COLLECTION);
        mongo.insert(invitation, MongoInvitations.COLLECTION);
        mongo.updateMulti(query(where("invitationId").is(travelling)), new Update().set("invitationId", own),
                MongoAppointments.COLLECTION);
    }
}
