# ms-traceability

Keeps every domain event of Yawar once, in a ledger that only grows, and shows the chain of each blood unit: donation,
fridges, reservation and hospital. Java 21, Spring Boot 4.1, hexagonal, PostgreSQL (`traceability_db`), RabbitMQ through
the inbox of `yawar-platform`. It publishes nothing. Decisions: [ADR-054](../docs/adr/ADR-054-ms-traceability-ledger.md).

- REST contract: [`docs/openapi/ms-traceability.yaml`](../docs/openapi/ms-traceability.yaml).
- Messages and the exact text of the hash: [`docs/asyncapi/ms-traceability.yaml`](../docs/asyncapi/ms-traceability.yaml).

## How it works
1. One queue takes the events from `yawar.events`: `donors.#`, `appointments.#`, `inventory.#`, `coldchain.#`,
   `distribution.#`, `notifications.#`, `campaigns.#` and `analytics.#`. What ms-analytics publishes is figures per
   blood type, with `demo: true` when they come from fictitious data. The events of a campaign name its blood type and no donor, and
   share no id and no `correlationId` with an event that names one (`CampaignLedgerJoinIT`). `userId` is removed from the payload before anything is stored.
2. The event is added to `event_ledger` with the hash of the row before it. Triggers refuse any change or removal.
3. In the same transaction, the chains of the units that the event touches are built again from the ledger, so the order of
   arrival does not matter. A link that has not arrived is listed in `missingLinks`.

When the rules of the chain change, raise `RebuildChains.VERSION`: the service projects all of them again when it starts.

## Routes (for the edge, YAW-261)
All are `GET`, need a token and have no body. The gateway and the service apply the same roles.

| Path | Roles |
|---|---|
| `/api/v1/traceability/units` | logistics, auditor, administrator |
| `/api/v1/traceability/units/{unitId}` | logistics, auditor, administrator |
| `/api/v1/traceability/events` | auditor, administrator |
| `/api/v1/traceability/events/export` | auditor, administrator |
| `/api/v1/traceability/integrity` | auditor, administrator |

The export answers `text/csv` and can take longer than the others: a month of events is written while it is read. A proxy
must not limit the whole response to 2 s (the current gateway limits only the time to the headers).

## Settings
| Variable or property | Default | Use |
|---|---|---|
| `TRACEABILITY_PORT` | 8087 | HTTP port |
| `TRACEABILITY_DB_HOST`, `_PORT`, `_NAME`, `_SSLMODE`, `_POOL_SIZE`, or `TRACEABILITY_DB_URL` | local PostgreSQL | datasource |
| `TRACEABILITY_DB_USER`, `TRACEABILITY_DB_PASSWORD` | `traceability_app`, none | login |
| `RABBITMQ_*`, `KEYCLOAK_*`, `EUREKA_*`, `CONFIG_*` | as every service | platform |
| `yawar.traceability.integrity.batch-size` | 5000 | rows per call of `/integrity` |
| `yawar.traceability.export.batch-size` | 500 | rows read at a time by the export |

## Run and test
```bash
make up PROFILE="platform traceability"
./mvnw -pl ms-traceability -am verify
```

## Before it is deployed
`ms-traceability.enabled` is `false` in the Helm chart, so no environment runs it. To turn it on, Terraform needs:
- an ECR repository `yawar/ms-traceability`;
- a node with room for 100m of CPU and 512 to 768 Mi of memory, with its label and taint, or a place on an existing one;
- up to 8 more connections in RDS. The database itself is created by the Job of the chart.
