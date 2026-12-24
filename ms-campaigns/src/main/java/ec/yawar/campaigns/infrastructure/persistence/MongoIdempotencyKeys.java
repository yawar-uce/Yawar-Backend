package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import ec.yawar.campaigns.application.ConcurrentChangeException;
import ec.yawar.campaigns.application.port.IdempotencyKeys;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Repository;

/** The collection {@code idempotency_keys}: the key is the id, and MongoDB deletes each document a day later. */
@Repository
class MongoIdempotencyKeys implements IdempotencyKeys, InitializingBean {

    static final String COLLECTION = "idempotency_keys";

    private final MongoTemplate mongo;

    MongoIdempotencyKeys(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void afterPropertiesSet() {
        mongo.indexOps(COLLECTION).createIndex(new Index().on("createdAt", Sort.Direction.ASC)
                .named("ttl_idempotency_keys").expire(Duration.ofHours(24)));
    }

    @Override
    public Optional<Entry> find(String key) {
        return mongo.find(query(where("_id").is(key)).limit(1), Document.class, COLLECTION).stream().findFirst()
                .map(document -> new Entry(document.getString("fingerprint"),
                        UUID.fromString(document.getString("campaignId"))));
    }

    @Override
    public void save(String key, String fingerprint, UUID campaignId, Instant now) {
        try {
            mongo.insert(new Document("_id", key).append("fingerprint", fingerprint)
                    .append("campaignId", campaignId.toString()).append("createdAt", Date.from(now)), COLLECTION);
        } catch (DuplicateKeyException e) {
            // Stored by a request that finished between the read and this write: the repeat will find it.
            throw new ConcurrentChangeException(e);
        }
    }
}
