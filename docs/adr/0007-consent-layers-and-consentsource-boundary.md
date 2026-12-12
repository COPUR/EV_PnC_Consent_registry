# ADR-0007: Consent Layers and the `ConsentSource` Boundary

- **Status:** Proposed (Kaneo `CON-10` / `K-16`; formal acceptance & catalogue scope decision tracked under `DEC-14` / `K-15`)
- **Date:** 2026-12-13
- **Requirement IDs:** `RC-01`, `RC-SRC-01`, `RC-GATE-001`, `RC-REV-001`, `RC-REC-001`
- **Source Analysis:** `EV_PnC_Consent_docs/architecture/consent-boundary-review.md` (§§ 1–9)
- **Deciders:** `CON` Squad (`application-architect`, `data-architect`, `business-architect`, `technology-architect`; PO acceptance in `DEC-14` / `K-15`)

---

## 1. Context

Two competing architectural interpretations of EV driver consent repeatedly caused boundary ambiguity across the EV PnC platform:

1. Whether our platform (`EV_PnC_Consent_*`) should delegate roaming consent management to a central state-operated **e-Devlet Mobility Consent Service (MCS)** (component `C3` in national hub requirements) or **EPDK** (`C1` charging data access point / `C2` TR identifier registry).
2. Where driver preference capture stops and where **KVKK data-controller accountability**, signed receipts (`ISO/IEC TS 27560:2023`), SCC safeguards, and fail-closed roaming Policy Decision Point (`PDP`) enforcement live.

Mixing these concerns blurs institutional ownership, couples our hot authorization path (`p95 <= 50 ms`, fail-closed) to an external state service with unknown SLA and an estimated 12–24 month rollout horizon, and pulls non-consent regulatory functions (`EPDK` charging station / ID allocation) into the consent bounded context.

### Three-Layer Decomposition

"Consent" is not one component; it decomposes into three distinct architectural layers:

| Layer | Responsibility | Owner / Operator | Runtime Coupling |
|---|---|---|---|
| **Layer 1: Own System of Record** | Data-controller proof (KVKK Law No. 6698), `ConsentGrant` aggregate, DPO safeguards (`SafeguardRecord`), signed `ISO/IEC TS 27560` JWS receipts, local SHA-256 hash chain (`decision_audit_records`), fail-closed roaming PDP (`p95 <= 50 ms`), grant/lifecycle `ev.consent.*` outbox (`RC-GATE-001`, `RC-REV-001`; `EV_PnC_Consent_audit` + `EV_PnC_Consent_infra` own external `>= 395d` WORM archival per `SEC 3` / `RC-RCP-002`) | `EV_PnC_Consent_registry` & `EV_PnC_Consent_decision` (`CON` squad); archival in `_audit`/`_infra` | Mandatory on the hot path; zero dependency on state MCS |
| **Layer 2: State Central MCS (C3)** | National citizen-facing single pane for viewing/revoking mobility consents (plus optional `vehicle.ownership.verify` / `contract.binding.verify`) | e-Devlet / DDO policy / Turksat ops (`EV_PNC_national-consent` publishes open-source reference/mock only) | Optional upstream source; never invoked synchronously on PDP `evaluate()` |
| **Layer 3: Anticorruption Bridge** | `EV_PnC_Consent_edevlet-bridge` translates upstream e-Devlet MCS FAPI2 / SSF signals into canonical `ConsentGrant` / revocation commands | `CON` squad (Wave 3 enabler boundary) | Optional async/event adapter feeding Layer 1 via the `ConsentSource` boundary |

**EPDK separation:** `EPDK` has **no consent role** (`C1` charging data access point and `C2` TR station/token allocation live in `EV_PNC_national-data`, sharing only `trust-contracts` with `EV_PNC_national-consent` per CCP/CRP/SAP/SDP packaging rules).

### Key Quality Drivers (Ordered)

1. **Controller Accountability:** Zero roaming transfers without verifiable consent receipt + safeguard record under KVKK.
2. **Hot-Path Availability & Latency:** Roaming PDP `p95 <= 50 ms`, fail closed on missing/expired/revoked state (`RC-GATE-001`).
3. **Pilot Independence:** Go-live without waiting on external e-Devlet MCS availability (`12–24` month uncertainty).
4. **Revocation SLA:** `<= 15 min` downstream hub token invalidation (`99%`, `RC-REV-001` / `RC-REV-003`).
5. **Multi-Tenant Neutrality:** Support additional eMSP tenants without operator lock-in.
6. **Operational Scope Budget:** `2–3` engineer squad budget; cannot operate public-sector utilities.

---

## 2. Considered Options (Weighted Evaluation, `consent-boundary-review.md` §§ 4, 8)

Four architectural options were evaluated against the six ordered drivers (weights `5, 5, 4, 4, 3, 4`; max `125`):

### Option A — State MCS Only (`59 / 125`, Rejected)
Delegate consent capture, storage, and decisioning to e-Devlet MCS.
- **Why rejected:** State MCS has no committed production SLA or launch date, breaks pilot independence (`1/5`), couples every real-time Plug&Charge/OCPI PDP check to external latency (`1/5`), and does not absolve our company of KVKK data-controller proof duties (`2/5`).

### Option B — Own Consent Registry Only (`107 / 125`, Fallback)
Operate Layer 1 (`EV_PnC_Consent_registry` + `EV_PnC_Consent_decision`) exclusively without any `ConsentSource` abstraction or bridge contract for e-Devlet MCS.
- **Why not primary (kept as clean fallback):** Satisfies pilot, latency, and controller accountability cleanly (`5/5` on top 3 drivers), but provides no clean seam if national MCS `roaming.share` or `vehicle.ownership.verify` launches later, risking core-model churn during integration (`3/5` neutrality).

### Option C — Hybrid System-of-Record + `ConsentSource` ACL Boundary (`114 / 125`, Chosen)
Retain `EV_PnC_Consent_*` (Layer 1) as the permanent, single-writer system of record and fail-closed PDP, while modeling origin channels cleanly behind a domain `ConsentSource` boundary (`MOBILE_APP`, `WEB_PORTAL`, `DPO_CONSOLE`, `EDEVLET_BRIDGE`) so Layer 2 (e-Devlet MCS) attaches solely through the optional Layer 3 Anticorruption Layer (`EV_PnC_Consent_edevlet-bridge`).
- **Why chosen:** Scores highest overall (`114/125`): full controller proof (`5/5`), local PDP latency (`5/5`), pilot independence (`5/5`), multi-tenant neutrality (`4/5`), and clean Dependency Inversion (`DIP`: core registry knows `ConsentSource`, never `mcs-contracts`).

### Option D — Build and Operate National MCS for the State (`69 / 125`, Rejected)
Build and run the central state MCS in production on behalf of public authorities.
- **Why rejected:** Violates operational scope (`1/5` against team budget and procurement boundaries). Our contribution is limited to publishing an open-source reference/mock in `EV_PNC_national-consent`; state authorities operate production.

*(Also explicitly rejected: making EPDK an owner of personal consent; EPDK covers infrastructure/ID allocation in `EV_PNC_national-data` only.)*

---

## 3. Decision

1. **System of Record & PDP:** The `EV_PnC_Consent_` family (`EV_PnC_Consent_registry`, `EV_PnC_Consent_decision`, `EV_PnC_Consent_contracts`) is the authoritative **system of record** for data-controller consent proofs (`ConsentGrant`, signed `ISO/IEC TS 27560` `ConsentReceipt`, `SafeguardRecord`) and the fail-closed roaming PDP. No runtime path depends on state MCS.
2. **Domain Representation & `ConsentSource` Boundary:**
   - Every grant (`ConsentGrant.source`, `GrantService`) and data-subject rights request (`RightsRequest.channel`, `RightsService`) explicitly tracks its originating `ConsentSource` (`MOBILE_APP`, `WEB_PORTAL`, `EDEVLET_BRIDGE`, `DPO_CONSOLE`) paired with `CollectionMethod` (`EXPLICIT_OPT_IN`, `EDEVLET_CONSENT_BRIDGE`, etc.) and receipt authentication context (`ReceiptService`: `"EDEVLET_BRIDGE"` -> `"EDEVLET_FAPI2"`, `"DPO_CONSOLE"` -> `"DPO_SSO_MFA"`, `"MOBILE_APP"` -> `"APP_MFA"`).
   - Upstream state MCS stays strictly external behind a dedicated **Conformist + Anticorruption Layer** (`EV_PnC_Consent_edevlet-bridge` -> `ConsentSourcePort` / `K-17`) that depends on `mcs-contracts` and translates SSF/FAPI2 events into idempotent `ConsentGrant` / revocation commands. Raw MCS wire models must never leak into `EV_PnC_Consent_registry` domain types or `EV_PnC_Consent_contracts` (`ev.consent.*`).
3. **Single-Writer & Transactional Outbox Idempotency:**
   - `EV_PnC_Consent_registry` remains the sole writer of `ConsentGrant` state and grant/safeguard/notice/rights/propagation `ev.consent.*` topics (`RC-GRT-005`; `EV_PnC_Consent_decision` writes only `ev.consent.decision-logged.v1`). Separation of duties (`SEC 3`, `RC-RCP-002`) keeps local SHA-256 audit chains in registry/decision while `EV_PnC_Consent_audit` (`consent-audit-archiver`) + `EV_PnC_Consent_infra` own immutable WORM archival.
   - Upstream MCS changes arrive as at-least-once events/commands. For `K-17` (`CON-15`), ingestion must deduplicate via deterministic `Idempotency-Key` / `event_id` keyed by upstream SSF event ID *before* receipt issuance and commit grant + receipt + idempotency + outbox rows within a single database transaction (avoiding cross-repository dual writes; also propagating `ConsentSource` on `RoamingGrantActive` per `roaming-consent-events-v1.yaml`).
4. **Conflict Resolution Invariant (Most-Restrictive-Wins / Fail Closed):**
   - Because `consent_grants` is keyed by `grant_id` PK and `GrantService.findLatestGrantForEvaluation` selects the latest row by `created_sequence`, `K-17` must enforce most-restrictive-wins across `(tenantId, driverRef, hubId, purposeCode)`: an `EDEVLET_BRIDGE` revocation revokes **all** active matching grants across channels with `RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED`, and evaluation/grant creation fails closed whenever an active upstream MCS revocation holds.
   - Revocation emits `RoamingGrantRevoked` to `ev.consent.grant-changed.v1` and `GrantRevoked` to `ev.consent.grant-event-logged.v1`, while `PropagationService` tracks downstream hub invalidation tasks on `ev.consent.revocation-propagation.v1` within the `<= 15 min` SLA (`RC-REV-003`).
   - While e-Devlet MCS is absent or unreachable, first-party channels (`MOBILE_APP`, `WEB_PORTAL`, `DPO_CONSOLE`) operate normally with zero degradation.
5. **Institutional Packaging Split:**
   - `EV_PNC_national-consent` (`C3` e-Devlet open-source reference/mock) and `EV_PNC_national-data` (`C1`, `C2`, `C4` EPDK side) stay separate repositories connected only via `trust-contracts` (`CCP` / `CRP` / `ADP` / `SDP` / `SAP`).

---

## 4. Consequences & Fitness Functions

### Positive
- **Zero external lock-in for pilot & production availability:** Local `MOBILE_APP`/`WEB_PORTAL` consent + PDP evaluation stay unaffected if e-Devlet MCS is delayed or down.
- **Deterministic KVKK / GDPR auditability:** Every decision and cross-border transfer has a tenant-scoped, JWS-signed ISO/IEC TS 27560 receipt and hash-chained WORM audit entry under controller custody regardless of origin channel.
- **Clean dependency direction:** `EV_PnC_Consent_registry` never imports `mcs-contracts`; only `EV_PnC_Consent_edevlet-bridge` sits on that edge.

### Trade-offs & Mitigations
- **Dual-surface UX + conflict rules:** Once MCS launches, a driver can view/revoke consent in both app and e-Devlet. Mitigated by deterministic most-restrictive-wins revocation (`UPSTREAM_EDEVLET_REVOKED`) and unified receipts carrying `ConsentSource`.
- **Bridge maintenance:** Maintaining `edevlet-bridge` + `mcs-contracts` mapping is deferred cleanly behind the `ConsentSource` boundary until Wave 3.

### Architectural Fitness Functions
1. **PDP isolation under MCS outage (`testkit`, CI):** With MCS mock down/disabled, PDP `evaluate()` passes fail-closed conformance at `p95 <= 50 ms`.
2. **ACL import hygiene (CI / packaging check):** Only `EV_PnC_Consent_edevlet-bridge` may depend on `mcs-contracts`; `EV_PnC_Consent_registry` rejects MCS DTO types outside the bridge boundary.
3. **Conflict fail-closed scenario (Gherkin / integration suite):** App `ACTIVE` + `EDEVLET_BRIDGE` revocation transitions grant to `REVOKED` (`UPSTREAM_EDEVLET_REVOKED`) and triggers revocation propagation.
4. **Revocation SLA contract (`<= 15 min`):** Enforced against SSF/bridge revocation propagation latency (`NHS-MCS-003` / `RC-REV-003`).

---

## 5. Open Questions & Acceptance Links

- **Legal / DPO confirmation (`TR-05`, `K-01`):** Extent to which e-Devlet MCS signed confirmations satisfy statutory KVKK controller proof alongside `ReceiptService` receipts.
- **Technical workshop:** State MCS adoption of the `roaming.share` scope and rollout schedule.
- **Cross-repo tracking:** Canonical source review lives in [`EV_PnC_Consent_docs/architecture/consent-boundary-review.md`](https://github.com/COPUR/EV_PnC_Consent_docs/blob/main/architecture/consent-boundary-review.md); formal catalogue scope + ADR-0007 acceptance is tracked in Kaneo `DEC-14` (`K-15`), runtime `ConsentSourcePort` + transactional/conflict invariants in `CON-15` (`K-17`), post-`UPSTREAM_EDEVLET_REVOKED` mobile re-opt-in reconciliation rules in `K-17`, and `RC-SRC-01` registration + cross-links in `EV_PnC_Consent_docs` and `EV_PNC_docs`.
