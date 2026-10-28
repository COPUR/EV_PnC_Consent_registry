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

Java 25, Spring Boot 4, Gradle; PostgreSQL and Kafka to come

## Infrastructure (BOM)

PostgreSQL HA, Kafka, HSM/KMS, K8s

## Scaling

Stateless API pods scale horizontally; PostgreSQL partitioned by tenant when a second tenant arrives; propagation workers scale on Kafka lag

## Run and test

Needs a JDK (Gradle downloads JDK 25 if it is missing).

```bash
./gradlew bootRun   # starts the API on http://localhost:8080
curl http://localhost:8080/actuator/health
./gradlew check     # lint (Checkstyle) and tests, including the end-to-end smoke test
```

CI (`.github/workflows/ci.yml`) runs `./gradlew check` on every pull request; the secrets scan runs in `auditor.yml`.

## Ownership

Owning squad: **CON Consent** (consent-agent, Kaneo board CON) · Backend team A · Visibility: public · Wave 1: now (Phase 0–1, Nov 2026 – Feb 2027)

## Status

Walking skeleton: a Spring Boot app with a health endpoint and a smoke test. Not production ready.

## License

Apache-2.0 (proposed)
