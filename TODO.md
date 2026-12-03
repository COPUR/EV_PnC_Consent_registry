# EV_PnC_Consent_registry — Active TODO Checklist

- [x] Bring `origin/feat/con-3-walking-skeleton` modules onto `main` without committing.
- [x] Upgrade `build.gradle` toolchain to `JavaLanguageVersion.of(26)` with Spring Boot `4.1.2` and zero Kotlin.
- [x] Add SHA-pinned `.github/workflows/ci.yml`, pinned `.github/workflows/auditor.yml`, `.github/CODEOWNERS`, `CLAUDE.md`, non-root `Dockerfile`, and `.gitignore` guardrails.
- [x] Verify `./gradlew clean check --no-daemon` passes 100% green and clean `.gradle`/`build` afterwards.
- [x] Wire Spring Data JDBC + Flyway + PostgreSQL tenant-scoped repositories (CON-7 / CON-30).
- [ ] Wire Kafka transactional outbox publisher (CON-8) and HSM/KMS receipt signing (CON-9).
