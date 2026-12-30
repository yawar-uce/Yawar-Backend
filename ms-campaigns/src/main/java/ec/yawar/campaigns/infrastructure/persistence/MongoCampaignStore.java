package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import ec.yawar.campaigns.application.CampaignAlreadyOpenException;
import ec.yawar.campaigns.application.StaleCampaignException;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.Audience;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CloseReason;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.ReplaceOptions;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

/**
 * The campaigns in the collection {@code campaigns}, one document each. Ids are stored as text and instants as dates
 * (milliseconds). Three members exist only for the indexes: {@code open} (present while DRAFT, READY or ACTIVE),
 * {@code pointKey} (the point, or {@link #EVERY_POINT}) and {@code endedAt} (closed or cancelled).
 *
 * <p>Every operation goes through the {@link MongoTemplate}, so it joins the transaction of the caller.
 */
@Repository
public class MongoCampaignStore implements CampaignStore, InitializingBean {

    public static final String COLLECTION = "campaigns";
    /** One open campaign per blood type and point: unique, and partial on {@code open}. */
    public static final String OPEN_INDEX = "uq_campaign_open";
    static final String EVERY_POINT = "ALL";

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id"));

    private final MongoTemplate mongo;

    MongoCampaignStore(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /** Creates the indexes that are missing; doing it again changes nothing. */
    @Override
    public void afterPropertiesSet() {
        var indexes = mongo.indexOps(COLLECTION);
        indexes.createIndex(new Index().on("bloodType", Sort.Direction.ASC).on("pointKey", Sort.Direction.ASC)
                .unique().named(OPEN_INDEX).partial(PartialIndexFilter.of(where("open").is(true))));
        indexes.createIndex(new Index().on("audience.requestId", Sort.Direction.ASC)
                .named("ix_campaign_audience_request").sparse());
        indexes.createIndex(new Index().on("createdAt", Sort.Direction.DESC).on("_id", Sort.Direction.DESC)
                .named("ix_campaign_newest"));
        indexes.createIndex(new Index().on("closesAt", Sort.Direction.ASC)
                .named("ix_campaign_expiry").partial(PartialIndexFilter.of(where("status").is("ACTIVE"))));
        indexes.createIndex(new Index().on("bloodType", Sort.Direction.ASC).on("pointKey", Sort.Direction.ASC)
                .on("endedAt", Sort.Direction.DESC).named("ix_campaign_ended").sparse());
        indexes.createIndex(new Index().on("endedAt", Sort.Direction.ASC).named("ix_campaign_ended_at").sparse());
    }

    @Override
    public void insert(Campaign campaign) {
        try {
            mongo.insert(document(campaign), COLLECTION);
        } catch (DuplicateKeyException e) {
            throw alreadyOpen(e, campaign);
        }
    }

    @Override
    public void update(Campaign campaign) {
        Query previous = query(where("_id").is(campaign.id().toString()).and("version").is(campaign.version() - 1));
        long replaced;
        try {
            replaced = mongo.replace(previous, document(campaign), ReplaceOptions.none(), COLLECTION)
                    .getMatchedCount();
        } catch (DuplicateKeyException e) {
            throw alreadyOpen(e, campaign);
        }
        if (replaced == 0) {
            throw new StaleCampaignException(campaign.id());
        }
    }

    @Override
    public Optional<Campaign> find(UUID id) {
        return one(query(where("_id").is(id.toString())));
    }

    @Override
    public Optional<Campaign> findOpen(BloodType bloodType, UUID pointId) {
        return one(query(where("bloodType").is(bloodType.name()).and("pointKey").is(pointKey(pointId))
                .and("open").is(true)));
    }

    @Override
    public Optional<Campaign> findByAudienceRequest(UUID requestId) {
        return one(query(where("audience.requestId").is(requestId.toString())));
    }

    @Override
    public Optional<Instant> lastEndedAt(BloodType bloodType, UUID pointId) {
        Query last = query(where("bloodType").is(bloodType.name()).and("pointKey").is(pointKey(pointId))
                .and("endedAt").exists(true)).with(Sort.by(Sort.Order.desc("endedAt"))).limit(1);
        last.fields().include("endedAt");
        return mongo.find(last, Document.class, COLLECTION).stream().findFirst()
                .map(document -> document.getDate("endedAt").toInstant());
    }

    @Override
    public Page search(Filter filter, int page, int size) {
        Criteria criteria = new Criteria();
        if (filter.status() != null) {
            criteria = criteria.and("status").is(filter.status().name());
        }
        if (filter.bloodType() != null) {
            criteria = criteria.and("bloodType").is(filter.bloodType().name());
        }
        if (filter.pointId() != null) {
            criteria = criteria.and("pointKey").is(filter.pointId().toString());
        }
        long total = mongo.count(query(criteria), COLLECTION);
        List<Campaign> items = mongo.find(query(criteria).with(NEWEST_FIRST).skip((long) page * size).limit(size),
                Document.class, COLLECTION).stream().map(MongoCampaignStore::campaign).toList();
        return new Page(items, total);
    }

    @Override
    public List<Campaign> expired(Instant now, int limit) {
        Query expired = query(where("status").is(CampaignStatus.ACTIVE.name()).and("closesAt").lte(Date.from(now)))
                .with(Sort.by(Sort.Order.asc("closesAt"), Sort.Order.asc("_id"))).limit(limit);
        return mongo.find(expired, Document.class, COLLECTION).stream().map(MongoCampaignStore::campaign).toList();
    }

    @Override
    public List<UUID> endedWithContacts(Instant notAfter, int limit) {
        Query old = query(where("endedAt").lte(Date.from(notAfter)).and("contactsErasedAt").exists(false))
                .with(Sort.by(Sort.Order.asc("endedAt"), Sort.Order.asc("_id"))).limit(limit);
        old.fields().include("_id");
        return mongo.find(old, Document.class, COLLECTION).stream()
                .map(found -> UUID.fromString(found.getString("_id"))).toList();
    }

    /** A campaign that ended is not replaced again, so the note stays. */
    @Override
    public void contactsErased(UUID id, Instant at) {
        mongo.updateFirst(query(where("_id").is(id.toString())),
                new Update().set("contactsErasedAt", Date.from(at)), COLLECTION);
    }

    @Override
    public List<Campaign> cancelledAfterLaunch(Instant since, int limit) {
        Query cancelled = query(where("status").is(CampaignStatus.CANCELLED.name()).and("launchedAt").ne(null)
                .and("cancelledAt").gte(Date.from(since)))
                .with(Sort.by(Sort.Order.desc("cancelledAt"), Sort.Order.asc("_id"))).limit(limit);
        return mongo.find(cancelled, Document.class, COLLECTION).stream().map(MongoCampaignStore::campaign).toList();
    }

    // --- mapping ----------------------------------------------------------------------------------------------------

    private Optional<Campaign> one(Query query) {
        return mongo.find(query.limit(1), Document.class, COLLECTION).stream().findFirst()
                .map(MongoCampaignStore::campaign);
    }

    /** Only the index of the open campaigns means "already open"; a repeated id is a defect and stays what it is. */
    private static RuntimeException alreadyOpen(DuplicateKeyException e, Campaign campaign) {
        if (e.getMessage() != null && e.getMessage().contains(OPEN_INDEX)) {
            return new CampaignAlreadyOpenException(campaign.bloodType(), campaign.pointId());
        }
        return e;
    }

    private static String pointKey(UUID pointId) {
        return pointId == null ? EVERY_POINT : pointId.toString();
    }

    private static Document document(Campaign campaign) {
        Audience audience = campaign.audience();
        Document document = new Document("_id", campaign.id().toString())
                .append("status", campaign.status().name())
                .append("origin", campaign.origin().name())
                .append("demo", campaign.demo())
                .append("bloodType", campaign.bloodType().name())
                .append("pointId", text(campaign.pointId()))
                .append("pointKey", pointKey(campaign.pointId()))
                .append("templateId", campaign.templateId())
                .append("templateVersion", campaign.templateVersion())
                .append("durationDays", campaign.durationDays())
                .append("forecastWeek", campaign.forecastWeek() == null ? null : campaign.forecastWeek().toString());
        Document audienceDocument = new Document("status", audience.status().name())
                .append("total", audience.total())
                .append("countedAt", date(audience.countedAt()));
        if (audience.requestId() != null) {
            audienceDocument.append("requestId", audience.requestId().toString());   // absent: out of the sparse index
        }
        document.append("audience", audienceDocument)
                .append("createdAt", date(campaign.createdAt()))
                .append("launchedAt", date(campaign.launchedAt()))
                .append("closesAt", date(campaign.closesAt()))
                .append("closedAt", date(campaign.closedAt()))
                .append("closeReason", campaign.closeReason() == null ? null : campaign.closeReason().name())
                .append("cancelledAt", date(campaign.cancelledAt()))
                .append("version", campaign.version());
        if (campaign.status().open()) {
            document.append("open", true);
        }
        Instant endedAt = campaign.closedAt() != null ? campaign.closedAt() : campaign.cancelledAt();
        if (endedAt != null) {
            document.append("endedAt", Date.from(endedAt));
        }
        return document;
    }

    private static Campaign campaign(Document document) {
        Document audience = document.get("audience", Document.class);
        return new Campaign(
                UUID.fromString(document.getString("_id")),
                CampaignStatus.valueOf(document.getString("status")),
                CampaignOrigin.valueOf(document.getString("origin")),
                document.getBoolean("demo", false),
                BloodType.valueOf(document.getString("bloodType")),
                uuid(document.getString("pointId")),
                document.getString("templateId"),
                document.getInteger("templateVersion"),
                document.getInteger("durationDays"),
                document.getString("forecastWeek") == null ? null : LocalDate.parse(document.getString("forecastWeek")),
                new Audience(Audience.Status.valueOf(audience.getString("status")), audience.getInteger("total"),
                        instant(audience.getDate("countedAt")), uuid(audience.getString("requestId"))),
                instant(document.getDate("createdAt")),
                instant(document.getDate("launchedAt")),
                instant(document.getDate("closesAt")),
                instant(document.getDate("closedAt")),
                document.getString("closeReason") == null ? null : CloseReason.valueOf(document.getString("closeReason")),
                instant(document.getDate("cancelledAt")),
                document.getLong("version"));
    }

    private static String text(UUID id) {
        return id == null ? null : id.toString();
    }

    private static UUID uuid(String text) {
        return text == null ? null : UUID.fromString(text);
    }

    private static Date date(Instant instant) {
        return instant == null ? null : Date.from(instant);
    }

    private static Instant instant(Date date) {
        return date == null ? null : date.toInstant();
    }
}
