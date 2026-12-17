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

Java 25 LTS (`options.release.set(25)`), Spring Boot `4.1.2`, Spring Data JDBC, Flyway, PostgreSQL (tenant-scoped schemas), Gradle `9.8.2`, Checkstyle (`maxWarnings = 0`), zero Kotlin (`ADR-0012 rev 0.4`); Kafka outbox relay and HSM/KMS signing planned for next waves.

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
- `dataact`: EV-13 EU Data Act third-party connected-vehicle & charging data sharing under consent and mandatory human confirmation ([`openapi/ev-data-act-sharing-v1.yaml`](openapi/ev-data-act-sharing-v1.yaml), [`asyncapi/ev-data-act-events-v1.yaml`](asyncapi/ev-data-act-events-v1.yaml): bounded `page`/`size` `GET /v1/data-act/shares`, `/{shareId}/confirm`, `/{shareId}/access`, `/{shareId}/revoke`, CloudEvents topic `ev.consent.data-act-share-changed.v1`, registered in [`api-manifest.yaml`](api-manifest.yaml)).
- `eudi`: EV-14 EUDI Wallet PID identity binding (`ES256`/`RS256` SD-JWT + `kb+jwt`, non-consent legal basis `EIDAS_2_ARF_PID_ONBOARDING`, zero PII persisted, [`openapi/ev-eudi-pid-v1.yaml`](openapi/ev-eudi-pid-v1.yaml), [`asyncapi/ev-eudi-pid-events-v1.yaml`](asyncapi/ev-eudi-pid-events-v1.yaml): `/v1/identity/eudi/issuers`, bounded `page`/`size` `/v1/identity/eudi/bindings`, `/{bindingId}/revoke`, topic `ev.consent.eudi-pid-changed.v1`, registered in [`api-manifest.yaml`](api-manifest.yaml)).
- `dashboard` & responsive UI (`CON-41`): operational `HealthStrip` + `P1-23` test health tile, Business KPIs (`EV-KPI-01..05`), charger freshness (`<=300s`), driver wallet spend caps, and typed OpenAPI 3.1 web console (`/`, `/api/v1/metrics`, `/api/v1/dashboard/summary`, `/api/v1/telemetry/chargers/freshness`, `/api/v1/driver/wallet-caps/{walletId}`, [`openapi/ev-dashboard-v1.yaml`](openapi/ev-dashboard-v1.yaml), [`api-manifest.yaml`](api-manifest.yaml)).

## BDAT Architecture & Point of View (PoV)

### Business Architecture
- **EV-KPI-01 (`business-architect`):** Active PnC contracts, consent grants, live EU Data Act consents (`CON-37`) & EUDI PID bindings (`CON-38`) plus `<= 5s` revocation propagation rate (`GET /api/v1/grants`, `GET /api/v1/dashboard/summary`).
- **EV-KPI-02 (`business-architect`):** Plug & Charge authorisation success rate across PDP decisions (`POST /api/v1/decisions/evaluate`, `GET /api/v1/dashboard/summary`).
- **EV-KPI-03 (`business-architect`):** Charging sessions & validated CDR reconciliation (`GET /api/v1/dashboard/summary`).
- **EV-KPI-04 (`business-architect`):** Fleet EVSE charger heartbeat freshness (`<= 300s`, target `>= 97.0%`, `GET /api/v1/telemetry/chargers/freshness`).
- **EV-KPI-05 (`business-architect`):** Invoice accuracy (`>= 99.9%`) and opt-in-gated loyalty redemption throughput (`GET /api/v1/dashboard/summary`).

### Data Architecture
- Strict `X-Tenant-Id` + verified JWT `tenant_id` partitioning across Spring Data JDBC tenant schemas (`GrantRepository`, `DecisionAuditRepository`, `PropagationRepository`, `RightsRepository`, `JdbcDataActShareRepository`, `JdbcEudiIdentityRepository`) and synchronized tenant-scoped driver wallet spend-cap state with deterministic `Idempotency-Key` replay protection.
- OpenAPI 3.1.0 (`jsonSchemaDialect: https://json-schema.org/draft/2020-12/schema`, zero `nullable: true`, `additionalProperties: false` on all objects) with pseudonymous `driverRef` identifiers only (`ADR-0013`).

### Application Architecture
- `DashboardReadModelService` aggregates live tenant repository counts alongside dry-run EV PnC projections (`registry.dashboard.dry-run-seed`), while `DriverWalletCapsController`, `DashboardController`, `TelemetryFreshnessController`, and `MetricsController` expose strictly typed Java record payloads (`zeroMapResponsesInControllers: true`).
- Responsive `360px–1440px` DOM-safe TypeScript console (`ui/src/client.ts`, `ui/src/app.ts`) generated directly from `openapi/ev-dashboard-v1.yaml` via `openapi-typescript`, implementing the shared `tokens.css` dark/light design system and HITL `REVOKE` confirmation drawer.

### Technology Architecture
- Java 25 LTS (`options.release.set(25)`), Spring Boot `4.1.2`, RS256 `BearerJwtAuthFilter` (deriving `sub`/`tenant_id`/`principal_role` from verified JWT claims), `DashboardSecurityHeadersFilter` (`'unsafe-inline'`-free CSP, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`), Checkstyle `10.26.1` (`maxWarnings = 0`), JaCoCo `0.8.16` (`>= 85%` LINE coverage), Redocly OpenAPI 3.1 lint, and Playwright + `@axe-core/playwright` WCAG 2.2 AA verification across `360/768/1280/1440px`.

### Point of View (PoV)
- **Driver:** Reviews active grants, inspects downloadable ISO/IEC TS 27560 signed receipts, sets Plug & Charge spend caps, and executes fail-closed HITL revocation on `360px` mobile screens (`>= 44x44px` touch targets).
- **Operator:** Monitors `HealthStrip` operational telemetry + `P1-23` CI test health, `EV-KPI-01..05` business targets, EVSE freshness alerts, and dispatches pending hub revocation tasks from desktop (`768px–1440px`) views with `DRY-RUN` / `PUBLISHING OFF` safety guardrails active by default.
- **Evidence Artifacts:** Desktop (`1280px`) and mobile (`360px`) light/dark Playwright + `@axe-core/playwright` WCAG 2.2 AA screenshots are stored under [`docs/evidence/con-41/`](docs/evidence/con-41/).

## License

Apache-2.0
