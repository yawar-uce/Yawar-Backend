# yawar-platform-mongo

The transactional outbox, its relay, the idempotent inbox and the purge of [`yawar-platform`](../yawar-platform)
for a service whose database is MongoDB (ms-campaigns). The service keeps using the same interfaces, the same
`BaseConsumer` and the same `yawar.platform.*` properties as a PostgreSQL service; only the storage changes.

```xml
<dependency>
    <groupId>ec.yawar</groupId>
    <artifactId>yawar-platform-mongo</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

The module brings `yawar-platform` without `spring-boot-starter-jdbc`: a MongoDB service has no `DataSource`, and
without JDBC the PostgreSQL half of `yawar-platform` stays off.

## What a service must configure

```yaml
spring:
  mongodb:
    uri: mongodb://user:password@host:27017/campaigns_db?replicaSet=rs0&authSource=admin
  rabbitmq:
    publisher-confirm-type: correlated   # required: the relay refuses to start without confirms…
    publisher-returns: true              # …and returns (unroutable commands are retried, not lost)
```

**MongoDB must run as a replica set**, even with one node: a standalone server has no transactions, and the outbox
is only an outbox when the state and the message are written in one transaction.

| Property | Default | Meaning |
|---|---|---|
| `yawar.platform.mongo.lease` | `30s` | how long a relay keeps the messages it took; longer than `yawar.platform.outbox.confirm-timeout`, or the service does not start |
| `yawar.platform.outbox.*`, `inbox.*`, `consumer.*` | as in `yawar-platform` | relay switch, poll interval, batch size, confirm timeout, retentions, attempts before the DLQ |

## What it creates

Active only when there is a `MongoTemplate` and the service has no `Outbox` of its own.

| Bean | Class | Notes |
|---|---|---|
| `PlatformTransactionManager` | `MongoTransactionManager` | Spring Boot creates none for MongoDB; `@Transactional` works with it |
| `Outbox` | `MongoOutbox` | one document of `outbox` per message, written in the transaction of the caller; refuses to work without one |
| `IdempotentInbox` | `MongoIdempotentInbox` | one document of `inbox` per event and consumer |
| `MessageRelay` | `MongoOutboxRelay` | off with `yawar.platform.outbox.relay-enabled=false` |
| `Purge` | `MongoPurge` | deletes published messages and inbox documents older than their retention |
| `PlatformScheduler`, `ConsumerSupport`, `ConsumerRegistrar`, exchanges | from `yawar-platform` | unchanged |

Collections and indexes are declared in code (`MongoPlatformIndexes`) and created at startup; creating them again
changes nothing, so there is no migration to run.

| Collection | `_id` | Indexes |
|---|---|---|
| `outbox` | the event id | `ix_outbox_pending` (`createdAt`, partial: `pending: true`), `ix_outbox_published` (`publishedAt`, sparse) |
| `inbox` | `<eventId>:<consumer>` | `ix_inbox_received` (`receivedAt`) |

## Differences from PostgreSQL

- **Several relays.** MongoDB has no `FOR UPDATE SKIP LOCKED`. A relay takes its batch with a lease: one update
  writes its token and an expiry on the documents that are free, and the relay publishes only the documents that
  carry its token. Two replicas never hold the same message. A relay that dies after taking a batch frees it when
  the lease ends, so the worst case is a delay of one lease, never a lost message.
- **Inbox.** The inbox is written with an upsert. Inside a MongoDB transaction a duplicate-key error aborts the
  transaction, so "insert and catch the duplicate" cannot be used.
- **Time.** Dates come from the `Clock` bean of the service (UTC by default), not from the database.

Everything else is the same and is checked by `OutboxInboxContract`, ten tests that run against both
implementations: a message is marked as published only after the confirm of the broker, a command nobody receives
is retried, an event without subscribers counts as published, a failed message waits 1 s, 2 s, 4 s … 60 s and never
blocks the ones behind it, delivery is at least once.

## Tests

```bash
./mvnw -B -pl yawar-platform-mongo -am verify
```

They need Docker: MongoDB 8.0 as a replica set of one node, RabbitMQ 4.2 and, for the shared contract only,
PostgreSQL 16 (Testcontainers). Time is a clock the tests move; no test waits for a lease or a retry.
