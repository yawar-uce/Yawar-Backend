package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import ec.yawar.campaigns.application.ConcurrentChangeException;
import ec.yawar.campaigns.application.port.InvitationCommands;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.campaigns.domain.InvitationState;
import ec.yawar.platform.mongo.MongoOutbox;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

/**
 * The commands of the invitations in the collection {@code outbox} of the platform. The command of an invitation is the
 * document whose {@code aggregateId} is the {@code publicId} of the invitation.
 *
 * <p>A command is taken back only while it waits: {@code pending} and with no lease in force, which is how the relay
 * marks what it is publishing. Each batch is one transaction (the commands deleted, their invitations CANCELLED, their
 * donors free), so a failure in the middle leaves no invitation without its command. When the relay takes one of those
 * commands at the same moment MongoDB aborts the batch; it is tried again, and what is still left waits for the next
 * call.
 */
@Repository
class MongoInvitationCommands implements InvitationCommands {

    private static final Logger log = LoggerFactory.getLogger(MongoInvitationCommands.class);
    private static final String SEND_INVITATION = "notifications.send-invitation";
    private static final int BATCH = 500;
    private static final int ATTEMPTS = 3;

    private final MongoTemplate mongo;
    private final UnitOfWork work;

    MongoInvitationCommands(MongoTemplate mongo, UnitOfWork work) {
        this.mongo = mongo;
        this.work = work;
    }

    @Override
    public int withdraw(UUID campaignId, UUID launchId, Instant now) {
        int stopped = 0;
        String after = "";
        while (true) {
            Query waiting = query(where("campaignId").is(campaignId.toString())
                    .and("state").is(InvitationState.PENDING.name()).and("_id").gt(after))
                    .with(Sort.by("_id")).limit(BATCH);
            waiting.fields().include("donorKey", "publicId");
            List<Document> batch = mongo.find(waiting, Document.class, MongoInvitations.COLLECTION);
            if (batch.isEmpty()) {
                return stopped;
            }
            after = batch.get(batch.size() - 1).getString("_id");
            // A donor who was forgotten meanwhile has no key left, and no contact either.
            Map<String, String> donorKeys = new LinkedHashMap<>();
            // One whose id was already dropped is older than any command that could still be taken back.
            batch.stream().filter(invitation -> invitation.getString("publicId") != null).forEach(invitation ->
                    donorKeys.put(invitation.getString("publicId"), invitation.getString("donorKey")));
            stopped += withdrawBatch(donorKeys, launchId, now);
        }
    }

    private int withdrawBatch(Map<String, String> donorKeys, UUID launchId, Instant now) {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                return work.run(() -> withdrawTogether(donorKeys, launchId, now));
            } catch (ConcurrentChangeException takenByTheRelay) {
                // The relay took one of those commands while they were being deleted: look again.
            }
        }
        log.info("A batch of {} invitation(s) was not withdrawn after {} attempts; the next call repeats it",
                donorKeys.size(), ATTEMPTS);
        return 0;
    }

    /** Runs in one transaction. @param donorKeys the key of the donor of each invitation, by its publicId */
    private int withdrawTogether(Map<String, String> donorKeys, UUID launchId, Instant now) {
        Query waiting = query(where("eventType").is(SEND_INVITATION).and("pending").is(true)
                .and("aggregateId").in(donorKeys.keySet()).andOperator(notBeingPublished(now)));
        waiting.fields().include("aggregateId");
        List<Document> commands = mongo.find(waiting, Document.class, MongoOutbox.COLLECTION);
        if (commands.isEmpty()) {
            return 0;
        }
        List<String> commandIds = commands.stream().map(command -> command.getString("_id")).toList();
        List<String> invitationIds = commands.stream().map(command -> command.getString("aggregateId")).toList();
        mongo.remove(query(where("_id").in(commandIds).and("pending").is(true).andOperator(notBeingPublished(now))),
                MongoOutbox.COLLECTION);
        mongo.updateMulti(query(where("publicId").in(invitationIds).and("state").is(InvitationState.PENDING.name())),
                new Update().set("state", InvitationState.CANCELLED.name()).set("cancelledAt", Date.from(now)),
                MongoInvitations.COLLECTION);
        List<String> freed = invitationIds.stream().map(donorKeys::get).filter(Objects::nonNull).toList();
        mongo.remove(query(where("_id").in(freed).and("launchId").is(launchId.toString())), MongoContacts.COLLECTION);
        return invitationIds.size();
    }

    @Override
    public int purgePublished(Instant publishedBefore) {
        return Math.toIntExact(mongo.remove(query(where("eventType").is(SEND_INVITATION)
                .and("publishedAt").lte(Date.from(publishedBefore))), MongoOutbox.COLLECTION).getDeletedCount());
    }

    /** Nobody holds the command, or the lease of the relay that held it ended. */
    private static Criteria notBeingPublished(Instant now) {
        return new Criteria().orOperator(where("leaseUntil").exists(false), where("leaseUntil").lte(Date.from(now)));
    }
}
