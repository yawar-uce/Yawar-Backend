package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import ec.yawar.campaigns.application.port.Contacts;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.BulkOperationException;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The collection {@code contacts}: one document per donor invited lately, whose id is the key of the donor. So the
 * unique index of {@code _id} is what allows one invitation per donor: a reservation is one upsert that only matches a
 * donor who is free ({@code freeAt} passed) or held by the same launch, and for a donor another launch holds it ends in
 * a duplicate key. MongoDB deletes each document when {@code freeAt} passes.
 */
@Repository
class MongoContacts implements Contacts, InitializingBean {

    static final String COLLECTION = "contacts";

    private static final int DUPLICATE_KEY = 11000;

    private final MongoTemplate mongo;
    private final TransactionTemplate outsideAnyTransaction;

    MongoContacts(MongoTemplate mongo, PlatformTransactionManager transactionManager) {
        this.mongo = mongo;
        this.outsideAnyTransaction = new TransactionTemplate(transactionManager);
        this.outsideAnyTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    @Override
    public void afterPropertiesSet() {
        mongo.indexOps(COLLECTION).createIndex(new Index().on("freeAt", Sort.Direction.ASC)
                .named("ttl_contacts_free").expire(Duration.ZERO));
        mongo.indexOps(COLLECTION).createIndex(new Index().on("launchId", Sort.Direction.ASC)
                .named("ix_contacts_launch"));
    }

    /**
     * Outside the transaction of the caller, on purpose: inside it one duplicate key would abort everything, and two
     * launches with the same donors would abort each other again and again. Each upsert is atomic by itself.
     */
    @Override
    public Set<String> reserve(Collection<String> donorKeys, UUID launchId, Instant now, Instant freeAt) {
        if (donorKeys.isEmpty()) {
            return Set.of();
        }
        String launch = launchId.toString();
        return outsideAnyTransaction.execute(status -> {
            BulkOperations upserts = mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, COLLECTION);
            for (String key : donorKeys) {
                upserts.upsert(query(where("_id").is(key).orOperator(where("freeAt").lte(Date.from(now)),
                                where("launchId").is(launch))),
                        new Update().set("launchId", launch).set("reservedAt", Date.from(now))
                                .set("freeAt", Date.from(freeAt)));
            }
            try {
                upserts.execute();
            } catch (DuplicateKeyException heldByAnotherLaunch) {
                // Expected: those donors were invited lately. The others of the batch were written.
            } catch (BulkOperationException e) {
                if (!e.getErrors().stream().allMatch(error -> error.getCode() == DUPLICATE_KEY)) {
                    throw e;
                }
            }
            Query mine = query(where("_id").in(donorKeys).and("launchId").is(launch));
            mine.fields().include("_id");
            Set<String> reserved = new LinkedHashSet<>();
            mongo.find(mine, Document.class, COLLECTION).forEach(contact -> reserved.add(contact.getString("_id")));
            return reserved;
        });
    }

    /** Inside the transaction of the caller: a read and then a write of one document, with no key that can clash. */
    @Override
    public void invited(String donorKey, UUID launchId, Instant at, Instant freeAt) {
        String launch = launchId.toString();
        Document held = mongo.findOne(query(where("_id").is(donorKey)), Document.class, COLLECTION);
        if (held == null) {
            mongo.insert(new Document("_id", donorKey).append("launchId", launch)
                    .append("reservedAt", Date.from(at)).append("freeAt", Date.from(freeAt)), COLLECTION);
        } else if (launch.equals(held.getString("launchId"))) {
            mongo.updateFirst(query(where("_id").is(donorKey).and("launchId").is(launch)),
                    new Update().set("freeAt", Date.from(freeAt)), COLLECTION);
        }
    }

    @Override
    public void release(String donorKey, UUID launchId) {
        mongo.remove(query(where("_id").is(donorKey).and("launchId").is(launchId.toString())), COLLECTION);
    }

    @Override
    public void dropFree(Instant now) {
        mongo.remove(query(where("freeAt").lte(Date.from(now))), COLLECTION);
    }

    @Override
    public void forget(String donorKey) {
        mongo.remove(query(where("_id").is(donorKey)), COLLECTION);
    }
}
