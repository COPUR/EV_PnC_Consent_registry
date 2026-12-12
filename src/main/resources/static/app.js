// Generated from ui/src/app.ts — do not edit manually.
(function (globalScope) {
  "use strict";
  var exports = {};
  function require(mod) {
    if (mod === "./client.js" || mod === "./client") return globalScope.EvPncConsentApi;
    throw new Error("Unsupported module in browser bundle: " + mod);
  }
"use strict";
const client_js_1 = require("./client.js");
const client = new client_js_1.EvPncDashboardClient();
let activeNav = "overview";
let activeMode = "all";
let autoChargeEnabled = true;
let activeRevokeGrantId = "";
let lastFocusedElement = null;
function byId(id) {
    const el = document.getElementById(id);
    if (!el) {
        throw new Error(`Missing required DOM element #${id}`);
    }
    return el;
}
function createEl(tag, className, text) {
    const node = document.createElement(tag);
    if (className) {
        node.className = className;
    }
    if (text !== undefined) {
        node.textContent = text;
    }
    return node;
}
function createStatusBadge(text, variant) {
    const badge = createEl("span", "status-badge", text);
    badge.dataset.variant = variant;
    return badge;
}
function appendDefinition(dl, term, value, valueClass) {
    dl.append(createEl("dt", undefined, term), createEl("dd", valueClass, value));
}
function createCell(content, className) {
    const td = createEl("td", className);
    if (typeof content === "string") {
        td.textContent = content;
    }
    else {
        td.appendChild(content);
    }
    return td;
}
function showAlert(title, detail, variant = "danger") {
    const banner = byId("error-banner");
    banner.dataset.variant = variant;
    byId("error-title").textContent = title;
    byId("error-detail").textContent = detail;
    banner.hidden = false;
}
function hideAlert() {
    byId("error-banner").hidden = true;
}
function badgeVariantForStatus(status) {
    switch (status.toUpperCase()) {
        case "OK":
        case "ACTIVE":
        case "FRESH":
        case "BILLED":
        case "DELIVERED":
            return "ok";
        case "WARN":
        case "PENDING":
        case "IN_PROGRESS":
        case "FAILED_RETRYABLE":
            return "warn";
        case "DANGER":
        case "REVOKED":
        case "STALE":
        case "DEAD_LETTER":
            return "danger";
        case "INFO":
        case "VALIDATED":
            return "info";
        default:
            return "neutral";
    }
}
function applySectionVisibility() {
    const isMobile = typeof window !== "undefined" && window.innerWidth < 768;
    const kpiSec = byId("section-kpis");
    const capsSec = byId("section-wallet-caps");
    const consentsSec = byId("section-consents");
    const sessionsSec = byId("section-sessions");
    const opsSec = byId("section-ops");
    const modeAllowsDriver = activeMode === "all" || activeMode === "driver";
    const modeAllowsOps = activeMode === "all" || activeMode === "operator";
    if (!isMobile) {
        kpiSec.hidden = false;
        capsSec.hidden = !modeAllowsDriver;
        consentsSec.hidden = !modeAllowsDriver;
        sessionsSec.hidden = !modeAllowsOps;
        opsSec.hidden = !modeAllowsOps;
    }
    else {
        kpiSec.hidden = activeNav !== "overview";
        capsSec.hidden = activeNav !== "overview" && activeNav !== "consents";
        consentsSec.hidden = activeNav !== "consents" && activeNav !== "overview";
        sessionsSec.hidden = activeNav !== "sessions" && activeNav !== "overview";
        opsSec.hidden = activeNav !== "ops" && activeNav !== "overview";
        if (activeMode === "driver") {
            sessionsSec.hidden = true;
            opsSec.hidden = true;
        }
        else if (activeMode === "operator") {
            capsSec.hidden = true;
        }
    }
    document.querySelectorAll(".nav-tab").forEach((btn) => {
        const target = btn.dataset.nav;
        btn.setAttribute("aria-current", target === activeNav ? "page" : "false");
    });
}
function renderHealth(healthStatus, metrics) {
    const availEl = byId("health-avail");
    if (!metrics) {
        availEl.textContent = `${healthStatus} (probe ready)`;
        return;
    }
    availEl.textContent = `${healthStatus} · ${metrics.availabilityPct.toFixed(2)}%`;
    byId("health-latency").textContent =
        `${metrics.latencyP95Ms.toFixed(1)}ms / ${metrics.latencyP99Ms.toFixed(1)}ms`;
    byId("health-error-rate").textContent = `${metrics.errorRatePct.toFixed(2)}%`;
    byId("health-queue-depth").textContent =
        `${metrics.propagationQueueDepth} prop · ${metrics.outboxDepth} outbox`;
    byId("health-job-outcomes").textContent =
        `${metrics.jobOutcomes.succeededCount} ok · ${metrics.dlqCount} DLQ`;
    byId("health-timestamp").textContent = `Measured ${metrics.measuredAt}`;
}
function renderKpiCards(summary) {
    const dryRunBadge = byId("badge-dry-run");
    dryRunBadge.textContent = summary.dryRun ? "DRY-RUN" : "LIVE";
    dryRunBadge.dataset.variant = summary.dryRun ? "warn" : "ok";
    const pubBadge = byId("badge-publishing");
    pubBadge.textContent = summary.publishingEnabled ? "PUBLISHING ON" : "PUBLISHING OFF";
    pubBadge.dataset.variant = summary.publishingEnabled ? "info" : "neutral";
    const testHealthEl = byId("health-test-summary");
    const th = summary.testHealth;
    testHealthEl.textContent =
        `${th.lastCiResult} · ${th.measuredCoveragePct.toFixed(1)}% (${th.unitTestsCount}u/${th.integrationTestsCount}i/${th.regressionTestsCount}r · ${th.flakyTests.length} flaky)`;
    const grid = byId("kpi-grid");
    const cards = summary.kpis.map((kpi, idx) => {
        const card = createEl("article", "kpi-card");
        const metaId = `kpi-meta-${idx}`;
        const variant = badgeVariantForStatus(kpi.status);
        const head = createEl("div", "kpi-card-head");
        const titleWrap = createEl("div");
        titleWrap.append(createEl("p", "kpi-name", `${kpi.kpiId} · ${kpi.name}`), createEl("p", "kpi-value", kpi.formattedValue));
        const infoBtn = createEl("button", "btn btn-icon", "Info");
        infoBtn.type = "button";
        infoBtn.setAttribute("aria-expanded", "false");
        infoBtn.setAttribute("aria-controls", metaId);
        infoBtn.setAttribute("aria-label", `Info: ${kpi.name}`);
        head.append(titleWrap, infoBtn);
        const footer = createEl("div", "kpi-footer");
        footer.append(createStatusBadge(kpi.status, variant), createEl("span", undefined, kpi.targetBand));
        const metaPanel = createEl("div", "kpi-meta-panel");
        metaPanel.id = metaId;
        metaPanel.hidden = true;
        const dl = createEl("dl");
        appendDefinition(dl, "Definition", kpi.definition);
        appendDefinition(dl, "Data Source", kpi.dataSource, "mono");
        appendDefinition(dl, "Owner", kpi.owner);
        metaPanel.appendChild(dl);
        infoBtn.addEventListener("click", () => {
            const expanded = infoBtn.getAttribute("aria-expanded") === "true";
            infoBtn.setAttribute("aria-expanded", String(!expanded));
            metaPanel.hidden = expanded;
        });
        card.append(head, footer, metaPanel);
        return card;
    });
    grid.replaceChildren(...cards);
}
function renderWalletCaps(caps) {
    byId("wallet-emaid-badge").textContent = `EMAID ${caps.emaId}`;
    byId("cap-session-input").value = caps.perSessionCapAed.toFixed(2);
    byId("cap-monthly-input").value = caps.monthlyCapAed.toFixed(2);
    autoChargeEnabled = caps.autoChargeEnabled;
    const sw = byId("cap-autocharge-switch");
    sw.setAttribute("aria-checked", String(autoChargeEnabled));
    sw.textContent = autoChargeEnabled ? "Auto-Charge: ON" : "Auto-Charge: OFF";
    byId("wallet-caps-status").textContent =
        `Loaded ${caps.walletId} v${caps.version} (${caps.currency}) · updated ${caps.updatedAt}`;
}
function createGrantActions(grant) {
    const actions = createEl("div", "card-actions");
    const receiptBtn = createEl("button", "btn btn-receipt", "Receipt");
    receiptBtn.type = "button";
    receiptBtn.dataset.grant = grant.grantId;
    receiptBtn.addEventListener("click", () => {
        void openReceiptDrawer(grant.grantId, receiptBtn);
    });
    const revokeBtn = createEl("button", "btn btn-danger btn-revoke", "Revoke");
    revokeBtn.type = "button";
    revokeBtn.dataset.grant = grant.grantId;
    revokeBtn.dataset.driver = grant.driverRef;
    revokeBtn.disabled = grant.status === "REVOKED";
    revokeBtn.addEventListener("click", () => {
        openRevokeDrawer(grant.grantId, grant.driverRef, revokeBtn);
    });
    actions.append(receiptBtn, revokeBtn);
    return actions;
}
function renderGrants(grants) {
    byId("grants-count-badge").textContent = `${grants.length} grants`;
    const tbody = byId("grants-tbody");
    const cards = byId("grants-card-list");
    const rowNodes = [];
    const cardNodes = [];
    for (const grant of grants.slice(0, 6)) {
        const variant = badgeVariantForStatus(grant.status);
        const row = createEl("tr");
        row.append(createCell(grant.driverRef, "mono"), createCell(grant.hubId), createCell(grant.purposeCode, "mono"), createCell(createStatusBadge(grant.status, variant)), createCell(createGrantActions(grant)));
        rowNodes.push(row);
        const card = createEl("article", "record-card");
        const head = createEl("div", "record-card-head");
        head.append(createEl("strong", "mono", grant.driverRef), createStatusBadge(grant.status, variant));
        const dl = createEl("dl", "record-dl");
        appendDefinition(dl, "Hub", grant.hubId);
        appendDefinition(dl, "Purpose", grant.purposeCode);
        card.append(head, dl, createGrantActions(grant));
        cardNodes.push(card);
    }
    tbody.replaceChildren(...rowNodes);
    cards.replaceChildren(...cardNodes);
}
function renderSessions(summary) {
    const sessions = summary.sessions;
    byId("sessions-count-badge").textContent = `${sessions.length} sessions`;
    const tbody = byId("sessions-tbody");
    const cards = byId("sessions-card-list");
    const rowNodes = [];
    const cardNodes = [];
    for (const sess of sessions.slice(0, 6)) {
        const variant = badgeVariantForStatus(sess.cdrStatus);
        const row = createEl("tr");
        row.append(createCell(sess.sessionId, "mono"), createCell(sess.evseId, "mono"), createCell(sess.driverRef, "mono"), createCell(sess.hubId), createCell(sess.kwhDelivered.toFixed(1)), createCell(sess.tariffAedPerKwh.toFixed(2)), createCell(sess.amountAed.toFixed(2)), createCell(createStatusBadge(sess.cdrStatus, variant)));
        rowNodes.push(row);
        const card = createEl("article", "record-card");
        const head = createEl("div", "record-card-head");
        head.append(createEl("strong", "mono", `${sess.sessionId} · ${sess.evseId}`), createStatusBadge(sess.cdrStatus, variant));
        const dl = createEl("dl", "record-dl");
        appendDefinition(dl, "Driver", sess.driverRef);
        appendDefinition(dl, "Delivered", `${sess.kwhDelivered.toFixed(1)} kWh @ ${sess.tariffAedPerKwh.toFixed(2)} AED/kWh`);
        appendDefinition(dl, "Amount", `${sess.amountAed.toFixed(2)} AED`);
        card.append(head, dl);
        cardNodes.push(card);
    }
    tbody.replaceChildren(...rowNodes);
    cards.replaceChildren(...cardNodes);
}
function renderOps(freshness, tasks) {
    const pendingCount = tasks.filter((t) => t.status === "PENDING" || t.status === "FAILED_RETRYABLE").length;
    byId("ops-summary-line").textContent =
        `Fleet Freshness: ${freshness.freshChargers}/${freshness.totalChargers} (${freshness.freshnessPct}%) <= ${freshness.thresholdSeconds}s · `
            + `Propagation Queue: ${pendingCount} pending (${tasks.length} total tasks)`;
    const tbody = byId("chargers-tbody");
    const cards = byId("chargers-card-list");
    const rowNodes = [];
    const cardNodes = [];
    const sorted = [...freshness.chargers].sort((a, b) => b.freshnessAgeSec - a.freshnessAgeSec).slice(0, 6);
    for (const ch of sorted) {
        const variant = badgeVariantForStatus(ch.status);
        const row = createEl("tr");
        row.append(createCell(ch.evseId, "mono"), createCell(ch.cpoId), createCell(ch.tariffAedPerKwh.toFixed(2)), createCell(`${ch.freshnessAgeSec}s`), createCell(createStatusBadge(ch.status, variant)));
        rowNodes.push(row);
        const card = createEl("article", "record-card");
        const head = createEl("div", "record-card-head");
        head.append(createEl("strong", "mono", ch.evseId), createStatusBadge(ch.status, variant));
        const dl = createEl("dl", "record-dl");
        appendDefinition(dl, "CPO", ch.cpoId);
        appendDefinition(dl, "Heartbeat Age", `${ch.freshnessAgeSec}s (${ch.tariffAedPerKwh.toFixed(2)} AED/kWh)`);
        card.append(head, dl);
        cardNodes.push(card);
    }
    tbody.replaceChildren(...rowNodes);
    cards.replaceChildren(...cardNodes);
}
async function openReceiptDrawer(grantId, trigger) {
    lastFocusedElement = trigger;
    try {
        const receipt = await client.getGrantReceipt(grantId);
        byId("receipt-meta").textContent =
            `Receipt ${receipt.receiptId} · Alg ${receipt.jws.alg} · Status ${receipt.status}`;
        byId("receipt-json-pre").textContent = JSON.stringify(receipt, null, 2);
        byId("receipt-drawer").hidden = false;
        byId("receipt-close-btn").focus();
    }
    catch (err) {
        const msg = err instanceof client_js_1.ApiClientError ? `${err.code}: ${err.detail}` : String(err);
        showAlert("Unable to load receipt", msg);
    }
}
function openRevokeDrawer(grantId, driverRef, trigger) {
    lastFocusedElement = trigger;
    activeRevokeGrantId = grantId;
    byId("revoke-target-summary").textContent =
        `Revoke grant ${grantId} for ${driverRef}. Emits instant hub propagation task (SLA <= 15m).`;
    byId("revoke-confirm-input").value = "";
    byId("revoke-error-text").textContent = "";
    byId("revoke-drawer").hidden = false;
    byId("revoke-confirm-input").focus();
}
function closeDrawers() {
    byId("receipt-drawer").hidden = true;
    byId("revoke-drawer").hidden = true;
    if (lastFocusedElement) {
        lastFocusedElement.focus();
        lastFocusedElement = null;
    }
}
async function optionalOperatorCall(fn) {
    try {
        return await fn();
    }
    catch (err) {
        if (err instanceof client_js_1.ApiClientError && err.status === 403) {
            return undefined;
        }
        throw err;
    }
}
async function optionalWalletCapsCall(walletId) {
    try {
        return await client.getDriverWalletCaps(walletId);
    }
    catch (err) {
        if (err instanceof client_js_1.ApiClientError && (err.status === 403 || err.status === 404)) {
            return undefined;
        }
        throw err;
    }
}
function renderMissingWalletCaps(walletId) {
    byId("wallet-caps-status").textContent =
        `No spend-cap profile saved yet for ${walletId} — enter limits and click Save Spend Caps.`;
}
async function refreshAllData() {
    hideAlert();
    const health = await client.getHealth();
    renderHealth(health.status);
    if (client.getSession().accessToken.trim().length === 0) {
        return;
    }
    const walletId = byId("wallet-id-select").value;
    const [metrics, summary, freshness, walletCaps, grants, tasks] = await Promise.all([
        optionalOperatorCall(() => client.getOperationalMetrics()),
        client.getDashboardSummary(),
        optionalOperatorCall(() => client.getChargerFreshness()),
        optionalWalletCapsCall(walletId),
        client.listGrants(),
        optionalOperatorCall(() => client.listPropagationTasks()),
    ]);
    if (!metrics && !freshness && !tasks && activeMode === "all") {
        activeMode = "driver";
        byId("view-mode-select").value = "driver";
        applySectionVisibility();
    }
    const authBadge = byId("badge-auth-status");
    authBadge.textContent = "SESSION ACTIVE";
    authBadge.dataset.variant = "ok";
    renderHealth(health.status, metrics);
    renderKpiCards(summary);
    if (walletCaps) {
        renderWalletCaps(walletCaps);
    }
    else {
        renderMissingWalletCaps(walletId);
    }
    renderGrants(grants);
    renderSessions(summary);
    if (freshness && tasks) {
        renderOps(freshness, tasks);
    }
    else {
        byId("ops-summary-line").textContent = "Operator telemetry restricted to EMSP / DPO / ADMIN roles.";
        byId("chargers-tbody").replaceChildren();
        byId("chargers-card-list").replaceChildren();
    }
}
function initializeUi() {
    const prefersDark = typeof window !== "undefined" &&
        typeof window.matchMedia === "function" &&
        window.matchMedia("(prefers-color-scheme: dark)").matches;
    const htmlEl = document.documentElement;
    const themeBtn = byId("theme-toggle");
    function syncThemeLabel() {
        const isDark = htmlEl.dataset.theme === "dark";
        themeBtn.setAttribute("aria-pressed", String(isDark));
        themeBtn.textContent = isDark ? "Light Mode" : "Dark Mode";
        themeBtn.setAttribute("aria-label", isDark ? "Light Mode — switch to light theme" : "Dark Mode — switch to dark theme");
    }
    htmlEl.dataset.theme = prefersDark ? "dark" : "light";
    syncThemeLabel();
    themeBtn.addEventListener("click", () => {
        htmlEl.dataset.theme = htmlEl.dataset.theme === "dark" ? "light" : "dark";
        syncThemeLabel();
    });
    byId("view-mode-select").addEventListener("change", (ev) => {
        activeMode = ev.target.value;
        applySectionVisibility();
    });
    document.querySelectorAll(".nav-tab").forEach((btn) => {
        btn.addEventListener("click", () => {
            activeNav = btn.dataset.nav ?? "overview";
            applySectionVisibility();
            const navMap = {
                overview: "section-kpis",
                consents: "section-consents",
                sessions: "section-sessions",
                ops: "section-ops",
            };
            const targetSection = document.getElementById(navMap[activeNav]);
            if (targetSection && typeof targetSection.scrollIntoView === "function") {
                targetSection.scrollIntoView({ behavior: "auto", block: "start" });
            }
        });
    });
    window.addEventListener("resize", () => applySectionVisibility());
    applySectionVisibility();
    byId("session-form").addEventListener("submit", async (ev) => {
        ev.preventDefault();
        const token = byId("session-token-input").value.trim();
        const tenantId = byId("tenant-id-input").value.trim();
        client.setSession({ accessToken: token, tenantId });
        try {
            await refreshAllData();
        }
        catch (err) {
            const msg = err instanceof client_js_1.ApiClientError ? `${err.code} (${err.status}): ${err.detail}` : String(err);
            showAlert("Session Connection Failed", msg);
        }
    });
    byId("cap-autocharge-switch").addEventListener("click", () => {
        autoChargeEnabled = !autoChargeEnabled;
        const sw = byId("cap-autocharge-switch");
        sw.setAttribute("aria-checked", String(autoChargeEnabled));
        sw.textContent = autoChargeEnabled ? "Auto-Charge: ON" : "Auto-Charge: OFF";
    });
    byId("wallet-id-select").addEventListener("change", async (ev) => {
        if (!client.getSession().accessToken.trim()) {
            return;
        }
        const walletId = ev.target.value;
        try {
            const caps = await optionalWalletCapsCall(walletId);
            if (caps) {
                renderWalletCaps(caps);
            }
            else {
                renderMissingWalletCaps(walletId);
            }
        }
        catch (err) {
            const msg = err instanceof client_js_1.ApiClientError ? `${err.code}: ${err.detail}` : String(err);
            showAlert("Unable to load wallet caps", msg);
        }
    });
    byId("wallet-caps-form").addEventListener("submit", async (ev) => {
        ev.preventDefault();
        const walletId = byId("wallet-id-select").value;
        const perSession = Number(byId("cap-session-input").value);
        const monthly = Number(byId("cap-monthly-input").value);
        try {
            const updated = await client.updateDriverWalletCaps(walletId, {
                perSessionCapAed: perSession,
                monthlyCapAed: monthly,
                autoChargeEnabled,
            });
            renderWalletCaps(updated);
            byId("wallet-caps-status").textContent =
                `Saved ${updated.walletId} v${updated.version}: ${updated.perSessionCapAed}/${updated.monthlyCapAed} AED`;
        }
        catch (err) {
            const msg = err instanceof client_js_1.ApiClientError ? `${err.code}: ${err.detail}` : String(err);
            showAlert("Wallet Cap Update Rejected", msg);
        }
    });
    byId("dispatch-prop-btn").addEventListener("click", async () => {
        try {
            const summary = await client.dispatchPropagation();
            byId("ops-summary-line").textContent =
                `Dispatched ${summary.processedCount} tasks (${summary.deliveredCount} delivered, ${summary.deadLetterCount} DLQ)`;
            await refreshAllData();
        }
        catch (err) {
            const msg = err instanceof client_js_1.ApiClientError ? `${err.code}: ${err.detail}` : String(err);
            showAlert("Propagation Dispatch Failed", msg);
        }
    });
    byId("receipt-close-btn").addEventListener("click", closeDrawers);
    byId("revoke-cancel-btn").addEventListener("click", closeDrawers);
    byId("revoke-confirm-btn").addEventListener("click", async () => {
        const phrase = byId("revoke-confirm-input").value.trim().toUpperCase();
        if (phrase !== "REVOKE") {
            byId("revoke-error-text").textContent = "Confirmation text must equal REVOKE.";
            return;
        }
        const reason = byId("revoke-reason-select").value;
        try {
            await client.revokeGrant(activeRevokeGrantId, {
                reasonCode: reason,
                initiatedBy: activeMode === "driver" ? "DATA_SUBJECT" : "ADMIN",
                reasonDetail: "Driver/Operator console HITL revocation",
            });
            closeDrawers();
            await refreshAllData();
        }
        catch (err) {
            const msg = err instanceof client_js_1.ApiClientError ? `${err.code}: ${err.detail}` : String(err);
            byId("revoke-error-text").textContent = msg;
        }
    });
    byId("error-retry-btn").addEventListener("click", () => {
        void refreshAllData().catch(() => { });
    });
    document.addEventListener("keydown", (ev) => {
        if (ev.key === "Escape") {
            closeDrawers();
        }
    });
    void client.getHealth().then((health) => renderHealth(health.status)).catch(() => { });
}
document.addEventListener("DOMContentLoaded", initializeUi);

})(window);
