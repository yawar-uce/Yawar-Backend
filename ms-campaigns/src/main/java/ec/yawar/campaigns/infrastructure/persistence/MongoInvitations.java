package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.campaigns.domain.InvitationState;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bson.BsonType;
import org.bson.Document;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

/**
 * The collections {@code invitations} (one document per invitation, with the key of the donor and never the id; its
 * {@code _id} never leaves this database, and {@code publicId}, the id ms-notifications knows it by, is here only
 * until its outcome arrives) and {@code launch_pages} (one per page of a launch that was handled; its id is the launch and the page number, so the
 * same page cannot be stored twice).
 */
@Repository
class MongoInvitations implements Invitations, InitializingBean {

    static final String COLLECTION = "invitations";
    static final String PAGES = "launch_pages";

    private final MongoTemplate mongo;

    /** @param cleaned asked for only so that what was stored before is cleaned first */
    MongoInvitations(MongoTemplate mongo, StoredDataMigration cleaned) {
        this.mongo = mongo;
    }

    @Override
    public void afterPropertiesSet() {
        mongo.indexOps(COLLECTION).createIndex(new Index().on("campaignId", Sort.Direction.ASC)
                .on("state", Sort.Direction.ASC).named("ix_invitation_campaign_state"));
        mongo.indexOps(COLLECTION).createIndex(new Index().on("donorKey", Sort.Direction.ASC).sparse()
                .named("ix_invitation_donor"));
        mongo.indexOps(COLLECTION).createIndex(new Index().on("publicId", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(where("publicId").type(BsonType.STRING.getValue())))
                .named("uq_invitation_public_id"));
        mongo.indexOps(PAGES).createIndex(new Index().on("launchId", Sort.Direction.ASC)
                .named("ix_launch_page_launch"));
        mongo.indexOps(PAGES).createIndex(new Index().on("campaignId", Sort.Direction.ASC)
                .named("ix_launch_page_campaign"));
    }

    @Override
    public boolean seen(UUID launchId, int page) {
        return mongo.exists(query(where("_id").is(pageId(launchId, page))), PAGES);
    }

    @Override
    public void add(Page page, List<Invitation> invitations) {
        mongo.insert(new Document("_id", pageId(page.launchId(), page.number()))
                .append("launchId", page.launchId().toString())
                .append("campaignId", page.campaignId().toString())
                .append("page", page.number())
                .append("pages", page.pages())
                .append("recipients", invitations.size()), PAGES);
        if (!invitations.isEmpty()) {
            mongo.insert(invitations.stream().map(invitation -> new Document("_id", UUID.randomUUID().toString())
                    .append("publicId", invitation.id().toString())
                    .append("campaignId", invitation.campaignId().toString())
                    .append("donorKey", invitation.donorKey())
                    .append("state", InvitationState.PENDING.name())
                    .append("createdAt", Date.from(invitation.createdAt()))).toList(), COLLECTION);
        }
    }

    @Override
    public Progress progress(UUID launchId) {
        Query pages = query(where("launchId").is(launchId.toString()));
        pages.fields().include("pages", "recipients");
        int seen = 0;
        int expected = 0;
        int recipients = 0;
        for (Document page : mongo.find(pages, Document.class, PAGES)) {
            seen++;
            expected = page.getInteger("pages");
            recipients += page.getInteger("recipients");
        }
        return new Progress(seen, expected, recipients);
    }

    @Override
    public Optional<Ended> end(UUID invitationId, InvitationState outcome) {
        // The id goes with the outcome, and no time of it is kept: ms-notifications has both, next to the donor.
        Document ended = mongo.findAndModify(query(where("publicId").is(invitationId.toString()).and("state")
                        .in(InvitationState.PENDING.name(), InvitationState.CANCELLED.name())),
                new Update().set("state", outcome.name()).set("publicId", null), Document.class, COLLECTION);
        if (ended == null) {
            return Optional.empty();
        }
        String campaignId = ended.getString("campaignId");
        Query launch = query(where("campaignId").is(campaignId)).limit(1);
        launch.fields().include("launchId");
        Document page = mongo.findOne(launch, Document.class, PAGES);
        return Optional.of(new Ended(UUID.fromString(campaignId), ended.getString("donorKey"),
                page == null ? null : UUID.fromString(page.getString("launchId"))));
    }

    @Override
    public Optional<UUID> latestCampaign(String donorKey) {
        Query last = query(where("donorKey").is(donorKey)).with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(1);
        last.fields().include("campaignId");
        return Optional.ofNullable(mongo.findOne(last, Document.class, COLLECTION))
                .map(found -> UUID.fromString(found.getString("campaignId")));
    }

    @Override
    public int forgetIds(Instant createdNotAfter) {
        // Only the ones that still have it: the partial index holds nothing else.
        return (int) mongo.updateMulti(query(where("publicId").type(BsonType.STRING.getValue())
                .and("createdAt").lte(Date.from(createdNotAfter))), new Update().set("publicId", null), COLLECTION)
                .getModifiedCount();
    }

    @Override
    public Optional<Invitation> latest(String donorKey, Instant notAfter) {
        Query last = query(where("donorKey").is(donorKey).and("createdAt").lte(Date.from(notAfter)))
                .with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(1);
        return Optional.ofNullable(mongo.findOne(last, Document.class, COLLECTION))
                .map(found -> new Invitation(UUID.fromString(found.getString("_id")),
                        UUID.fromString(found.getString("campaignId")), donorKey,
                        found.getDate("createdAt").toInstant()));
    }

    @Override
    public int forgetCampaign(UUID campaignId) {
        return (int) mongo.updateMulti(query(where("campaignId").is(campaignId.toString()).and("donorKey")
                .exists(true)), new Update().unset("donorKey"), COLLECTION).getModifiedCount();
    }

    @Override
    public void forgetDonor(String donorKey) {
        mongo.updateMulti(query(where("donorKey").is(donorKey)), new Update().unset("donorKey"), COLLECTION);
    }

    private static String pageId(UUID launchId, int page) {
        return launchId + ":" + page;
    }
}
