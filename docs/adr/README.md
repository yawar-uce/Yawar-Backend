# docs/adr

Architecture Decision Records (Nygard format).

| ADR | Title | Status |
|---|---|---|
| [ADR-048](ADR-048-ms-appointments-booking.md) | ms-appointments booking model: conditional-UPDATE capacity, eligibility projection, donation recording | Proposed |
| [ADR-049](ADR-049-ms-cold-chain-pipeline.md) | Cold chain pipeline: MQTT, Kafka, TimescaleDB, excursions via outbox, in-cluster TimescaleDB | Proposed |
| [ADR-050](ADR-050-rds-postgresql.md) | Amazon RDS for PostgreSQL in QA and production, one database per service created by a Helm Job | Proposed |
| [ADR-051](ADR-051-edge-api-amazon-http-api.md) | Edge API (Amazon API Gateway HTTP API + VPC Link) in front of the API Gateway | Proposed |
| [ADR-052](ADR-052-ms-donors-eligibility.md) | ms-donors eligibility by time (RN-01), published as versioned snapshots; the donation consumer; consent granted | Proposed |
| [ADR-053](ADR-053-ms-distribution-saga.md) | ms-distribution: dispatch saga, priority before the outbox, hospital from the claim `site` | Proposed |
| [ADR-054](ADR-054-ms-traceability-ledger.md) | ms-traceability: append-only ledger with a hash chain, the chains of the units, who sees the donor | Proposed |
| [ADR-055](ADR-055-ms-notifications.md) | ms-notifications: who is told what, the contact directory, consent, its own Telegram bot | Proposed |
| [ADR-056](ADR-056-contact-after-deletion.md) | Asking a donor to contact the blood bank, and a restricted retention that is off (amends ADR-047) | Proposed |
| [ADR-058](ADR-058-ms-analytics.md) | ms-analytics: ClickHouse over HTTP, events from RabbitMQ instead of Kafka (pending confirmation), an allow-list of fields, publishing without an outbox, fictitious data | Proposed |
| [ADR-057](ADR-057-ms-campaigns.md) | ms-campaigns: MongoDB, the audience by command, donors behind a keyed hash, launch by a person, who owns the opt-out | Proposed |
| [ADR-059](ADR-059-no-time-of-an-appointment.md) | ms-campaigns keeps no time of an appointment and no travelling id of an invitation: the decision is stored, never the instant (amends ADR-057) | Proposed |
