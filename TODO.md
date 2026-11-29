# EV_PnC_Consent_registry — Active TODO Checklist

- [x] Bring `origin/feat/con-3-walking-skeleton` modules onto `main` without committing.
- [x] Upgrade `build.gradle` toolchain to `JavaLanguageVersion.of(26)` with Spring Boot `4.1.2` and zero Kotlin.
- [x] Add SHA-pinned `.github/workflows/ci.yml`, pinned `.github/workflows/auditor.yml`, `.github/CODEOWNERS`, `CLAUDE.md`, non-root `Dockerfile`, and `.gitignore` guardrails.
- [x] Verify `./gradlew clean check --no-daemon` passes 100% green and clean `.gradle`/`build` afterwards.
- [ ] Wire Flyway + PostgreSQL repositories and Kafka outbox publisher in Wave 2.
