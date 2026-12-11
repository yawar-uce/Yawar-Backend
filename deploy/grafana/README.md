# deploy/grafana

Grafana as code. Today: the dashboard of the cold chain (YAW-244, ADR-049).

```
coldchain/
  dashboards/coldchain.json                 the dashboard "Yawar cold chain" (uid yawar-coldchain)
  provisioning/datasources/coldchain-postgres.yaml    coldchain_db, read-only role, uid yawar-coldchain-pg
  provisioning/datasources/coldchain-prometheus.yaml  Prometheus of otel-lgtm, uid prometheus (compose only)
  provisioning/dashboards/coldchain.yaml    file provider: loads /var/lib/yawar-dashboards
  coldchain-dashboard.test.mjs              checks that need no database (run by CI)
```

## Which data source, and why

The panels use two, both provisioned:

| Data source | Used for | Why |
|---|---|---|
| **PostgreSQL** (`grafana-postgresql-datasource`) on `coldchain_db`, role `grafana_reader` | temperature per fridge with its allowed range, the status table, open excursions, excursions per day, the 5-minute aggregate | The numbers of the dashboard (status, range, excursions) live only in the database; ADR-049 decided it ("a PostgreSQL data source with a read-only role"). The readings are a hypertable, the aggregate is `reading_5min`. No exporter would have the allowed range of each fridge or the history of excursions. |
| **Prometheus** (`prometheus`, the one of otel-lgtm) | ingestion rate, publish retries (back-pressure), stalled seconds, ingest lag, poison records, readings of unknown fridges | The service already exports these counters and the gauge over OTLP (`coldchain.readings.*`, `coldchain.ingest.*`). They are runtime facts, not database content, and Prometheus gives rates for free. Nothing new is exported. |

The status in the table restates the rule of `GET /api/v1/fridges` in SQL (an open excursion wins over silence; a fresh
reading outside the range is an excursion; no reading or an old one is no data). The variable *Silent after (s)* (a fixed
list, 30, 60, 120 or 300; never free text, because its value goes into the SQL) must equal `COLDCHAIN_STALE_AFTER` of the
service (60 s).

Two details of the temperature panel. The allowed range of a fridge is drawn from the `fridge` table as two points at the
ends of the time range, so it does not depend on the readings (a silent fridge still shows its range). The series is read
from the raw readings while the interval is under 5 minutes and from the continuous aggregate `reading_5min` from 5 minutes
on (an average of 5-minute averages), so a week does not scan the hypertable. *Excursions per day* counts calendar days in
America/Guayaquil, not UTC.

## The read-only role

`grafana_reader` is created by [`deploy/local/timescaledb/grafana-reader.sh`](../local/timescaledb/grafana-reader.sh), not
by a Flyway migration (a migration cannot carry a password). It is idempotent and runs as the database superuser after
ms-cold-chain has created its tables:

- can connect and `SELECT` on `fridge`, `fridge_last_reading`, `excursion`, `reading`, `reading_5min`, nothing else
  (no write, no DDL, not the outbox or the inbox);
- its sessions are read-only, a statement ends after 10 s, at most 5 connections.

The password comes from the environment, never from the repository: `GRAFANA_DB_PASSWORD` in `deploy/local/.env`
(compose) or the Secret `coldchain-grafana-secrets` (Kubernetes, made by `create-secrets.sh`). Grafana expands
`$COLDCHAIN_GRAFANA_DB_PASSWORD` in the data source file. The script never puts it on a command line: psql reads it from its
own environment (`\getenv`, psql 15 or later), it runs with the logging guard of `files/rds/bootstrap-databases.sh` (a failing
statement is not logged with its password) and in one transaction, so a failure leaves the role as it was.

## Local (compose, profile `coldchain-grafana`)

```
make up PROFILE="platform coldchain coldchain-grafana"      # needs GRAFANA_DB_PASSWORD and GRAFANA_ADMIN_PASSWORD in deploy/local/.env
```
Both keys may be missing from an older `.env` without breaking the other profiles: the services of this profile refuse to
start without them (the reader script and the Grafana entrypoint check), and nothing else reads them.

Adds two containers on top of `coldchain` and nothing to the default stack: `coldchain-grafana-reader` (one-shot, runs the
script) and `grafana-coldchain` (Grafana 13.3.1, the version of otel-lgtm 0.41.1) on <http://localhost:3001>, user `admin`,
password `GRAFANA_ADMIN_PASSWORD`, bound to 127.0.0.1. It is not the otel-lgtm Grafana because that container belongs to the
default stack. The ingestion panels need otel-lgtm running (its Prometheus receives the OTLP metrics).

## Kubernetes (Helm chart `deploy/helm/yawar`)

Off by default. `--set observability.coldChain.enabled=true` (with `timescaledb.enabled=true`) mounts the same files into the
Grafana of otel-lgtm (`<publicUrl>/grafana/`), takes `grafana-postgresql-datasource` out of `disabledPlugins`, and runs the
post-install Job `coldchain-grafana-reader`. See the chart README, "Observability".

## Checks

- `node --test deploy/grafana/coldchain/*.test.mjs` (CI, job `security`): the JSON parses; every panel and query uses a
  provisioned data source of the right type; every query that reads the readings has a time filter; every table has a
  `LIMIT`; every variable is defined; no free-text variable reaches a query; the grid does not overlap; the panels the story
  asks for exist; the metrics queried are the ones the service registers; no password is written in a provisioning file.
- `GrafanaDashboardQueriesIT` (ms-cold-chain, `make test-it S=ms-cold-chain`): runs every SQL panel against a real
  TimescaleDB with the real migrations, **as `grafana_reader`**, with seeded data, and checks what the role cannot do.
