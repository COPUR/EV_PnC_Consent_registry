# EV_PnC_Consent_registry

Core consent service (modular monolith): catalogue, notices, grants, receipts, safeguards, rights, tenancy; also runs revocation propagation workers as a separate deployable.

Part of the **EV Owners Roaming Consent** project: a central, neutral consent registry and decision point for EV owners' roaming data (which hub may receive which data, for which purpose, under which KVKK safeguard). Repo family plan: `repo-plan/consent/README.md` in the project files.

## Scope

- Modules: catalogue, notices, grants, receipts, safeguards, rights, tenancy, propagation
- Signed receipts (JWS) with keys from the HSM/KMS
- Outbox pattern to Kafka for grant events
- Separate deployables from one repo: registry-api, propagation-worker

## Requirements

RC-CAT-*, RC-GRANT-*, RC-REC-*, RC-REV-*, RC-RIGHTS-*, RC-LEGAL-*, RC-TEN-* (see `EV_PnC_Consent_docs`, specs from `roaming-consent/spec.md`)

## Tech stack

Java 26 (`JavaLanguageVersion.of(26)`), Spring Boot `4.1.2`, Spring Data JDBC, Flyway, PostgreSQL (tenant-scoped schemas), Gradle `9.8.2`, Checkstyle (`maxWarnings = 0`), zero Kotlin (`ADR-0012 rev 0.4`); Kafka outbox relay and HSM/KMS signing planned for next waves.

## Infrastructure (BOM)

PostgreSQL HA, Kafka, HSM/KMS, K8s

## Scaling

Stateless API pods scale horizontally; PostgreSQL partitioned by tenant when a second tenant arrives; propagation workers scale on Kafka lag

## Run and test

Needs JDK 26 (Gradle downloads JDK 26 if it is missing). Set `REGISTRY_DB_URL`, `REGISTRY_DB_USERNAME`, and `REGISTRY_DB_PASSWORD` for PostgreSQL runtime (`bootRun`); tests use H2 in PostgreSQL compatibility mode with Flyway migrations.

```bash
./gradlew bootRun   # starts the API on http://localhost:8080 (requires PostgreSQL)
curl http://localhost:8080/actuator/health
./gradlew check     # lint (Checkstyle) and tests, including Flyway tenant-schema and smoke tests
```

CI (`.github/workflows/ci.yml`) runs `./gradlew check` on every pull request; the secrets scan runs in `auditor.yml`.

## Ownership

Owning squad: **CON Consent** (consent-agent, Kaneo board CON) · Backend team A · Visibility: public · Wave 1: now (Phase 0–1, Nov 2026 – Feb 2027)

## Status

Modular monolith core implemented with Spring Data JDBC + PostgreSQL tenant-scoped schemas (Flyway-migrated `registry_global` control-plane schema + per-tenant `tenant_*` schemas) and JUnit 5 integration/unit test coverage (Kafka outbox relay and HSM/KMS integrations remain planned):

- `tenancy`: tenant isolation (`X-Tenant-Id`), principal scoping, and role enforcement (`DRIVER`, `EMSP_SERVICE`, `DPO`, `ADMIN`).
- `catalogue`: tenant-scoped roaming hubs and processing purposes (`/api/v1/catalogue/hubs`, `/api/v1/catalogue/purposes`).
- `safeguards`: KVKK Art. 9 cross-border transfer safeguards (`/api/v1/safeguards`, `/api/v1/safeguards/{hubId}/revoke`).
- `notices`: versioned consent notices aligned to catalogue purposes with canonical SHA-256 hash calculation and verification (`/api/v1/notices`, `/api/v1/notices/{noticeId}`).
- `grants` & `receipts`: consent grant lifecycle, idempotent creation/revocation, and ECDSA P-256 (`ES256`) signed ISO/IEC TS 27560 receipts (`/api/v1/grants`, `/api/v1/grants/{grantId}/revoke`, `/api/v1/grants/{grantId}/receipt`).
- `decision`: fail-closed Policy Decision Point (PDP) with TTL bounding and hash-chained decision audit records (`/api/v1/decisions/evaluate`, `/api/v1/decisions/audit`).
- `rights`: KVKK Art. 11 data-subject rights requests (`ACCESS`, `RECTIFICATION`, `ERASURE`, `WITHDRAWAL`, `OBJECTION`) with automatic active grant revocation on `ERASURE`/`WITHDRAWAL` resolution (`/api/v1/rights/requests`, `/api/v1/rights/requests/{requestId}/resolve`).
- `propagation`: roaming-hub revocation propagation queue with 15-minute SLA (`dueAt`), retry/dead-letter transitions, dispatch, and acknowledgement (`/api/v1/propagation/tasks`, `/api/v1/propagation/dispatch`, `/api/v1/propagation/tasks/{taskId}/ack`).
- `mandate`: EV-J family-local autonomous agent mandates, per-vehicle/day/month spend caps, counterparty allow-lists, per-agent kill switches, and guarded MCP tool server ([`openapi/ev-mandate-mcp-v1.yaml`](openapi/ev-mandate-mcp-v1.yaml): `/v1/mandates`, `/v1/agents/{agentId}/kill-switch`, `/v1/mcp/tools`, `/v1/mcp/tools/{toolName}/invoke`).
- `dataact`: EV-13 EU Data Act third-party connected-vehicle & charging data sharing under consent and mandatory human confirmation ([`openapi/ev-data-act-sharing-v1.yaml`](openapi/ev-data-act-sharing-v1.yaml), [`asyncapi/ev-data-act-events-v1.yaml`](asyncapi/ev-data-act-events-v1.yaml): `/v1/data-act/shares`, `/{shareId}/confirm`, `/{shareId}/access`, `/{shareId}/revoke`, CloudEvents topic `ev.consent.data-act-share-changed.v1`, Api-Souq-Plus catalog alignment).
- `eudi`: EV-14 EUDI Wallet PID identity binding (`ES256`/`RS256` SD-JWT + `kb+jwt`, non-consent legal basis `EIDAS_2_ARF_PID_ONBOARDING`, zero PII persisted, [`openapi/ev-eudi-pid-v1.yaml`](openapi/ev-eudi-pid-v1.yaml), [`asyncapi/ev-eudi-pid-events-v1.yaml`](asyncapi/ev-eudi-pid-events-v1.yaml): `/v1/identity/eudi/issuers`, `/v1/identity/eudi/bindings`, `/{bindingId}/revoke`, topic `ev.consent.eudi-pid-changed.v1`).

## License

Apache-2.0
