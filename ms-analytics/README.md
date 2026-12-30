# ms-analytics

The history of what happened in the network, as figures: stock, donations, expiry, demand, alerts and campaigns, and
the forecast of the demand (YAW-DOC-07 §7.3.8, EP-08, RF-32…RF-36). It keeps a copy of the events of the other
services, without personal data, and answers the dashboard from it.

- Port **8089**, package `ec.yawar.analytics`, hexagonal layout (`domain`, `application`, `infrastructure`,
  `interfaces`) checked by `ArchitectureTest`.
- Database: **ClickHouse** `analytics_db`, through its HTTP interface with the HTTP client of the JDK. There is no
  driver and no JDBC on the classpath (`NoJdbcTest`), and only the package `infrastructure.clickhouse` may open an
  HTTP connection.
- No PostgreSQL: the service starts without a `DataSource` and without the outbox and inbox tables of
  `yawar-platform`, of which it uses the envelope, the consumer template and the tracing.
- It talks to the other services through RabbitMQ only (C-02). Contracts: `docs/openapi/ms-analytics.yaml` and
  `docs/asyncapi/ms-analytics.yaml`.
- Security: resource server for Keycloak tokens (audience `yawar-api`). The probes, `/info` and `/v3/api-docs` are
  public; every other path is denied until it has its own rule.

## Configuration

Everything comes from the environment; nothing in `application.yml` is a credential.

| Variable | Default | Meaning |
|---|---|---|
| `ANALYTICS_PORT` | `8089` | HTTP port |
| `ANALYTICS_DB_URL` | `http://localhost:8123` | HTTP interface of ClickHouse |
| `ANALYTICS_DB_NAME`, `ANALYTICS_DB_USER` | `analytics_db`, `analytics_app` | database and account; never the account `default` |
| `ANALYTICS_DB_PASSWORD` | none: required | password of the account |
| `RABBITMQ_*`, `KEYCLOAK_*`, `EUREKA_*`, `CONFIG_*`, `OTEL_EXPORTER_OTLP_ENDPOINT` | as in the other services | broker, tokens, discovery, configuration, traces |

`yawar.analytics.clickhouse.connect-timeout` (2 s) and `query-timeout` (5 s) bound every call. `yawar-config` has no
file for this service: its values are here, and `application*.yml` of that repository still applies.

## ClickHouse

`ClickHouse` is the only door to the database: `query` (rows as JSON), `execute`, `insert` (one request per batch,
`JSONEachRow`) and `ping`. Values never go inside the SQL text: they travel as parameters (`{name:Type}`), escaped
the way ClickHouse reads them. The password goes in a header, never in the address.

An answer of ClickHouse is one of two things for the rest of the service:

- `ClickHouseUnavailableException`: not now. No answer, a timeout, a refused account, or one of the codes that mean
  the server is busy or short of memory (159, 202, 209, 210, 241, 242). The caller may try again later.
- `ClickHouseQueryException` with the code: the statement itself is wrong. Trying again changes nothing.

`/health/ready` includes ClickHouse (`clickHouse`), so a replica that cannot reach it gets no traffic, and comes back
alone when ClickHouse does.

### Schema migrations

The schema is in `src/main/resources/db/clickhouse/V<number>__<name>.sql` and is applied at startup, before the
service takes traffic. The migrator is the service's own (`ClickHouseMigrator`): Flyway has no ClickHouse support
kept by its own team, and what is needed is small.

- Versions are `1, 2, 3…` without gaps; a file name that does not match, a gap or a repeated number stops the start.
- Statements end with `;` at the end of a line; lines that start with `--` are comments.
- Each applied file is written down in `schema_migrations` with the SHA-256 of its content. A file that changed after
  it was applied, or an applied version whose file is gone, stops the start: a new change is a new file.
- ClickHouse has no transactions over DDL: a file is recorded after its last statement, so a file that failed half
  way is run again from its first statement. Write every statement so that it can be repeated
  (`CREATE TABLE IF NOT EXISTS`, `ALTER TABLE … ADD COLUMN IF NOT EXISTS`).

## Running it locally

```bash
make up PROFILE=analytics        # ClickHouse, RabbitMQ, Keycloak, the platform services and ms-analytics
```

The profile starts no other business service. ClickHouse runs in its own container
(`clickhouse/clickhouse-server:26.8.75.5-alpine`) with 1 GB and the caches, pools and system tables cut down to that
size (`deploy/local/clickhouse`); only its HTTP port is published, and only on `127.0.0.1`. Its single account is the
one of this service (`ANALYTICS_DB_USER`, `ANALYTICS_DB_PASSWORD` in `deploy/local/.env`): the image removes
`default`, and the entrypoint refuses to start with an empty password before the data directory is touched.
`.github/scripts/test-local-stack.sh` checks all of it without starting anything.

Do not start the profiles `campaigns` and `analytics` together on a machine with little memory: MongoDB and ClickHouse
take 1.5 GB between them before either service starts.

## Tests

```bash
./mvnw -pl ms-analytics -am verify
```

The integration tests start ClickHouse and RabbitMQ with Testcontainers; ClickHouse gets the same image, the same
1 GiB and the same settings files as the local stack. Time is a fixed clock.
