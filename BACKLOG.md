# EV_PnC_Consent_registry — Backlog

## Completed (Wave 1)
- [x] **CON-3 (Modular Monolith Core)**: Implemented `tenancy`, `catalogue`, `safeguards`, `notices`, `grants`, `receipts`, `decision`, `rights`, and `propagation` modules with Checkstyle (`maxWarnings = 0`) and JUnit 5 integration/unit tests.
- [x] **CON-3b (Java 26 & Governance Upgrade)**: Upgraded Gradle toolchain to Java 26 (`ADR-0012 rev 0.4`) on Spring Boot 4.1.2, added non-root `Dockerfile`, SHA-pinned `.github/workflows/ci.yml`, `.github/workflows/auditor.yml`, `.github/CODEOWNERS`, `CLAUDE.md`, and artifact guardrails.

## Next Waves (Wave 2–3)
- [x] **CON-7 (PostgreSQL + Flyway Persistence)**: Replaced in-memory runtime repositories with Spring Data JDBC + PostgreSQL tenant-scoped schemas and Flyway migrations (`registry_global` + per-tenant `tenant_*`).
- [ ] **CON-8 (Transactional Outbox & Kafka Relay)**: Emit `ev.consent.grant-changed.v1`, `ev.consent.grant-event-logged.v1`, `ev.consent.safeguard-changed.v1`, `ev.consent.notice-published.v1`, `ev.consent.rights-request-changed.v1`, and `ev.consent.revocation-propagation.v1` via outbox.
- [ ] **CON-9 (HSM/KMS Receipt Signing)**: Replace local ES256 keypair with HSM/KMS signing adapter for `RC-REC-001`.
