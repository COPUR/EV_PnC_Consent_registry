import {
  ApiClientError,
  EvPncDashboardClient,
  type ChargerFreshnessListResponse,
  type ConsentReceiptResponse,
  type DashboardSummaryResponse,
  type DriverWalletCapsResponse,
  type GrantResponse,
  type KpiMetric,
  type OperationalMetricsResponse,
  type PropagationTaskResponse,
} from "./client.js";

type NavSection = "overview" | "consents" | "sessions" | "ops";
type PersonaMode = "all" | "driver" | "operator";
type BadgeVariant = "ok" | "warn" | "danger" | "info" | "neutral";

const client = new EvPncDashboardClient();
let activeNav: NavSection = "overview";
let activeMode: PersonaMode = "all";
let autoChargeEnabled = true;
let activeRevokeGrantId = "";
let lastFocusedElement: HTMLElement | null = null;

function byId<T extends HTMLElement>(id: string): T {
  const el = document.getElementById(id);
  if (!el) {
    throw new Error(`Missing required DOM element #${id}`);
  }
  return el as T;
}

function createEl<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  className?: string,
  text?: string,
): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) {
    node.className = className;
  }
  if (text !== undefined) {
    node.textContent = text;
  }
  return node;
}

function createStatusBadge(text: string, variant: BadgeVariant): HTMLSpanElement {
  const badge = createEl("span", "status-badge", text);
  badge.dataset.variant = variant;
  return badge;
}

function appendDefinition(dl: HTMLDListElement, term: string, value: string, valueClass?: string): void {
  dl.append(createEl("dt", undefined, term), createEl("dd", valueClass, value));
}

function createCell(content: string | Node, className?: string): HTMLTableCellElement {
  const td = createEl("td", className);
  if (typeof content === "string") {
    td.textContent = content;
  } else {
    td.appendChild(content);
  }
  return td;
}

function showAlert(title: string, detail: string, variant: "danger" | "info" = "danger"): void {
  const banner = byId<HTMLDivElement>("error-banner");
  banner.dataset.variant = variant;
  byId<HTMLElement>("error-title").textContent = title;
  byId<HTMLElement>("error-detail").textContent = detail;
  banner.hidden = false;
}

function hideAlert(): void {
  byId<HTMLDivElement>("error-banner").hidden = true;
}

function badgeVariantForStatus(status: string): BadgeVariant {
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

function applySectionVisibility(): void {
  const isMobile = typeof window !== "undefined" && window.innerWidth < 768;
  const kpiSec = byId<HTMLElement>("section-kpis");
  const capsSec = byId<HTMLElement>("section-wallet-caps");
  const consentsSec = byId<HTMLElement>("section-consents");
  const sessionsSec = byId<HTMLElement>("section-sessions");
  const opsSec = byId<HTMLElement>("section-ops");

  const modeAllowsDriver = activeMode === "all" || activeMode === "driver";
  const modeAllowsOps = activeMode === "all" || activeMode === "operator";

  if (!isMobile) {
    kpiSec.hidden = false;
    capsSec.hidden = !modeAllowsDriver;
    consentsSec.hidden = !modeAllowsDriver;
    sessionsSec.hidden = !modeAllowsOps;
    opsSec.hidden = !modeAllowsOps;
  } else {
    kpiSec.hidden = activeNav !== "overview";
    capsSec.hidden = activeNav !== "overview" && activeNav !== "consents";
    consentsSec.hidden = activeNav !== "consents" && activeNav !== "overview";
    sessionsSec.hidden = activeNav !== "sessions" && activeNav !== "overview";
    opsSec.hidden = activeNav !== "ops" && activeNav !== "overview";
    if (activeMode === "driver") {
      sessionsSec.hidden = true;
      opsSec.hidden = true;
    } else if (activeMode === "operator") {
      capsSec.hidden = true;
    }
  }

  document.querySelectorAll<HTMLButtonElement>(".nav-tab").forEach((btn) => {
    const target = btn.dataset.nav as NavSection | undefined;
    btn.setAttribute("aria-current", target === activeNav ? "page" : "false");
  });
}

function renderHealth(healthStatus: string, metrics?: OperationalMetricsResponse): void {
  const availEl = byId<HTMLElement>("health-avail");
  if (!metrics) {
    availEl.textContent = `${healthStatus} (probe ready)`;
    return;
  }
  availEl.textContent = `${healthStatus} · ${metrics.availabilityPct.toFixed(2)}%`;
  byId<HTMLElement>("health-latency").textContent =
    `${metrics.latencyP95Ms.toFixed(1)}ms / ${metrics.latencyP99Ms.toFixed(1)}ms`;
  byId<HTMLElement>("health-error-rate").textContent = `${metrics.errorRatePct.toFixed(2)}%`;
  byId<HTMLElement>("health-queue-depth").textContent =
    `${metrics.propagationQueueDepth} prop · ${metrics.outboxDepth} outbox`;
  byId<HTMLElement>("health-job-outcomes").textContent =
    `${metrics.jobOutcomes.succeededCount} ok · ${metrics.dlqCount} DLQ`;
  byId<HTMLElement>("health-timestamp").textContent = `Measured ${metrics.measuredAt}`;
}

function renderKpiCards(summary: DashboardSummaryResponse): void {
  const dryRunBadge = byId<HTMLElement>("badge-dry-run");
  dryRunBadge.textContent = summary.dryRun ? "DRY-RUN" : "LIVE";
  dryRunBadge.dataset.variant = summary.dryRun ? "warn" : "ok";

  const pubBadge = byId<HTMLElement>("badge-publishing");
  pubBadge.textContent = summary.publishingEnabled ? "PUBLISHING ON" : "PUBLISHING OFF";
  pubBadge.dataset.variant = summary.publishingEnabled ? "info" : "neutral";

  const testHealthEl = byId<HTMLElement>("health-test-summary");
  const th = summary.testHealth;
  testHealthEl.textContent =
    `${th.lastCiResult} · ${th.measuredCoveragePct.toFixed(1)}% (${th.unitTestsCount}u/${th.integrationTestsCount}i/${th.regressionTestsCount}r · ${th.flakyTests.length} flaky)`;

  const grid = byId<HTMLElement>("kpi-grid");
  const cards: HTMLElement[] = summary.kpis.map((kpi: KpiMetric, idx: number) => {
    const card = createEl("article", "kpi-card");
    const metaId = `kpi-meta-${idx}`;
    const variant = badgeVariantForStatus(kpi.status);

    const head = createEl("div", "kpi-card-head");
    const titleWrap = createEl("div");
    titleWrap.append(
      createEl("p", "kpi-name", `${kpi.kpiId} · ${kpi.name}`),
      createEl("p", "kpi-value", kpi.formattedValue),
    );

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

function renderWalletCaps(caps: DriverWalletCapsResponse): void {
  byId<HTMLElement>("wallet-emaid-badge").textContent = `EMAID ${caps.emaId}`;
  byId<HTMLInputElement>("cap-session-input").value = caps.perSessionCapAed.toFixed(2);
  byId<HTMLInputElement>("cap-monthly-input").value = caps.monthlyCapAed.toFixed(2);
  autoChargeEnabled = caps.autoChargeEnabled;
  const sw = byId<HTMLButtonElement>("cap-autocharge-switch");
  sw.setAttribute("aria-checked", String(autoChargeEnabled));
  sw.textContent = autoChargeEnabled ? "Auto-Charge: ON" : "Auto-Charge: OFF";
  byId<HTMLElement>("wallet-caps-status").textContent =
    `Loaded ${caps.walletId} v${caps.version} (${caps.currency}) · updated ${caps.updatedAt}`;
}

function createGrantActions(grant: GrantResponse): HTMLDivElement {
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

function renderGrants(grants: GrantResponse[]): void {
  byId<HTMLElement>("grants-count-badge").textContent = `${grants.length} grants`;
  const tbody = byId<HTMLElement>("grants-tbody");
  const cards = byId<HTMLElement>("grants-card-list");
  const rowNodes: HTMLTableRowElement[] = [];
  const cardNodes: HTMLElement[] = [];

  for (const grant of grants.slice(0, 6)) {
    const variant = badgeVariantForStatus(grant.status);

    const row = createEl("tr");
    row.append(
      createCell(grant.driverRef, "mono"),
      createCell(grant.hubId),
      createCell(grant.purposeCode, "mono"),
      createCell(createStatusBadge(grant.status, variant)),
      createCell(createGrantActions(grant)),
    );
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

function renderSessions(summary: DashboardSummaryResponse): void {
  const sessions = summary.sessions;
  byId<HTMLElement>("sessions-count-badge").textContent = `${sessions.length} sessions`;
  const tbody = byId<HTMLElement>("sessions-tbody");
  const cards = byId<HTMLElement>("sessions-card-list");
  const rowNodes: HTMLTableRowElement[] = [];
  const cardNodes: HTMLElement[] = [];

  for (const sess of sessions.slice(0, 6)) {
    const variant = badgeVariantForStatus(sess.cdrStatus);

    const row = createEl("tr");
    row.append(
      createCell(sess.sessionId, "mono"),
      createCell(sess.evseId, "mono"),
      createCell(sess.driverRef, "mono"),
      createCell(sess.hubId),
      createCell(sess.kwhDelivered.toFixed(1)),
      createCell(sess.tariffAedPerKwh.toFixed(2)),
      createCell(sess.amountAed.toFixed(2)),
      createCell(createStatusBadge(sess.cdrStatus, variant)),
    );
    rowNodes.push(row);

    const card = createEl("article", "record-card");
    const head = createEl("div", "record-card-head");
    head.append(createEl("strong", "mono", `${sess.sessionId} · ${sess.evseId}`), createStatusBadge(sess.cdrStatus, variant));

    const dl = createEl("dl", "record-dl");
    appendDefinition(dl, "Driver", sess.driverRef);
    appendDefinition(
      dl,
      "Delivered",
      `${sess.kwhDelivered.toFixed(1)} kWh @ ${sess.tariffAedPerKwh.toFixed(2)} AED/kWh`,
    );
    appendDefinition(dl, "Amount", `${sess.amountAed.toFixed(2)} AED`);

    card.append(head, dl);
    cardNodes.push(card);
  }

  tbody.replaceChildren(...rowNodes);
  cards.replaceChildren(...cardNodes);
}

function renderOps(freshness: ChargerFreshnessListResponse, tasks: PropagationTaskResponse[]): void {
  const pendingCount = tasks.filter((t) => t.status === "PENDING" || t.status === "FAILED_RETRYABLE").length;
  byId<HTMLElement>("ops-summary-line").textContent =
    `Fleet Freshness: ${freshness.freshChargers}/${freshness.totalChargers} (${freshness.freshnessPct}%) <= ${freshness.thresholdSeconds}s · `
    + `Propagation Queue: ${pendingCount} pending (${tasks.length} total tasks)`;

  const tbody = byId<HTMLElement>("chargers-tbody");
  const cards = byId<HTMLElement>("chargers-card-list");
  const rowNodes: HTMLTableRowElement[] = [];
  const cardNodes: HTMLElement[] = [];

  const sorted = [...freshness.chargers].sort((a, b) => b.freshnessAgeSec - a.freshnessAgeSec).slice(0, 6);
  for (const ch of sorted) {
    const variant = badgeVariantForStatus(ch.status);

    const row = createEl("tr");
    row.append(
      createCell(ch.evseId, "mono"),
      createCell(ch.cpoId),
      createCell(ch.tariffAedPerKwh.toFixed(2)),
      createCell(`${ch.freshnessAgeSec}s`),
      createCell(createStatusBadge(ch.status, variant)),
    );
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

async function openReceiptDrawer(grantId: string, trigger: HTMLElement): Promise<void> {
  lastFocusedElement = trigger;
  try {
    const receipt: ConsentReceiptResponse = await client.getGrantReceipt(grantId);
    byId<HTMLElement>("receipt-meta").textContent =
      `Receipt ${receipt.receiptId} · Alg ${receipt.jws.alg} · Status ${receipt.status}`;
    byId<HTMLElement>("receipt-json-pre").textContent = JSON.stringify(receipt, null, 2);
    byId<HTMLElement>("receipt-drawer").hidden = false;
    byId<HTMLButtonElement>("receipt-close-btn").focus();
  } catch (err) {
    const msg = err instanceof ApiClientError ? `${err.code}: ${err.detail}` : String(err);
    showAlert("Unable to load receipt", msg);
  }
}

function openRevokeDrawer(grantId: string, driverRef: string, trigger: HTMLElement): void {
  lastFocusedElement = trigger;
  activeRevokeGrantId = grantId;
  byId<HTMLElement>("revoke-target-summary").textContent =
    `Revoke grant ${grantId} for ${driverRef}. Emits instant hub propagation task (SLA <= 15m).`;
  byId<HTMLInputElement>("revoke-confirm-input").value = "";
  byId<HTMLElement>("revoke-error-text").textContent = "";
  byId<HTMLElement>("revoke-drawer").hidden = false;
  byId<HTMLInputElement>("revoke-confirm-input").focus();
}

function closeDrawers(): void {
  byId<HTMLElement>("receipt-drawer").hidden = true;
  byId<HTMLElement>("revoke-drawer").hidden = true;
  if (lastFocusedElement) {
    lastFocusedElement.focus();
    lastFocusedElement = null;
  }
}

async function optionalOperatorCall<T>(fn: () => Promise<T>): Promise<T | undefined> {
  try {
    return await fn();
  } catch (err) {
    if (err instanceof ApiClientError && err.status === 403) {
      return undefined;
    }
    throw err;
  }
}

async function optionalWalletCapsCall(walletId: string): Promise<DriverWalletCapsResponse | undefined> {
  try {
    return await client.getDriverWalletCaps(walletId);
  } catch (err) {
    if (err instanceof ApiClientError && (err.status === 403 || err.status === 404)) {
      return undefined;
    }
    throw err;
  }
}

function renderMissingWalletCaps(walletId: string): void {
  byId<HTMLElement>("wallet-caps-status").textContent =
    `No spend-cap profile saved yet for ${walletId} — enter limits and click Save Spend Caps.`;
}

async function refreshAllData(): Promise<void> {
  hideAlert();
  const health = await client.getHealth();
  renderHealth(health.status);

  if (client.getSession().accessToken.trim().length === 0) {
    return;
  }

  const walletId = byId<HTMLSelectElement>("wallet-id-select").value;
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
    byId<HTMLSelectElement>("view-mode-select").value = "driver";
    applySectionVisibility();
  }

  const authBadge = byId<HTMLElement>("badge-auth-status");
  authBadge.textContent = "SESSION ACTIVE";
  authBadge.dataset.variant = "ok";

  renderHealth(health.status, metrics);
  renderKpiCards(summary);
  if (walletCaps) {
    renderWalletCaps(walletCaps);
  } else {
    renderMissingWalletCaps(walletId);
  }
  renderGrants(grants);
  renderSessions(summary);
  if (freshness && tasks) {
    renderOps(freshness, tasks);
  } else {
    byId<HTMLElement>("ops-summary-line").textContent = "Operator telemetry restricted to EMSP / DPO / ADMIN roles.";
    byId<HTMLElement>("chargers-tbody").replaceChildren();
    byId<HTMLElement>("chargers-card-list").replaceChildren();
  }
}

function initializeUi(): void {
  const prefersDark =
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-color-scheme: dark)").matches;
  const htmlEl = document.documentElement;
  const themeBtn = byId<HTMLButtonElement>("theme-toggle");

  function syncThemeLabel(): void {
    const isDark = htmlEl.dataset.theme === "dark";
    themeBtn.setAttribute("aria-pressed", String(isDark));
    themeBtn.textContent = isDark ? "Light Mode" : "Dark Mode";
    themeBtn.setAttribute(
      "aria-label",
      isDark ? "Light Mode — switch to light theme" : "Dark Mode — switch to dark theme",
    );
  }

  htmlEl.dataset.theme = prefersDark ? "dark" : "light";
  syncThemeLabel();

  themeBtn.addEventListener("click", () => {
    htmlEl.dataset.theme = htmlEl.dataset.theme === "dark" ? "light" : "dark";
    syncThemeLabel();
  });

  byId<HTMLSelectElement>("view-mode-select").addEventListener("change", (ev) => {
    activeMode = (ev.target as HTMLSelectElement).value as PersonaMode;
    applySectionVisibility();
  });

  document.querySelectorAll<HTMLButtonElement>(".nav-tab").forEach((btn) => {
    btn.addEventListener("click", () => {
      activeNav = (btn.dataset.nav as NavSection) ?? "overview";
      applySectionVisibility();
      const navMap: Record<NavSection, string> = {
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

  byId<HTMLFormElement>("session-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const token = byId<HTMLInputElement>("session-token-input").value.trim();
    const tenantId = byId<HTMLInputElement>("tenant-id-input").value.trim();
    client.setSession({ accessToken: token, tenantId });
    try {
      await refreshAllData();
    } catch (err) {
      const msg = err instanceof ApiClientError ? `${err.code} (${err.status}): ${err.detail}` : String(err);
      showAlert("Session Connection Failed", msg);
    }
  });

  byId<HTMLButtonElement>("cap-autocharge-switch").addEventListener("click", () => {
    autoChargeEnabled = !autoChargeEnabled;
    const sw = byId<HTMLButtonElement>("cap-autocharge-switch");
    sw.setAttribute("aria-checked", String(autoChargeEnabled));
    sw.textContent = autoChargeEnabled ? "Auto-Charge: ON" : "Auto-Charge: OFF";
  });

  byId<HTMLSelectElement>("wallet-id-select").addEventListener("change", async (ev) => {
    if (!client.getSession().accessToken.trim()) {
      return;
    }
    const walletId = (ev.target as HTMLSelectElement).value;
    try {
      const caps = await optionalWalletCapsCall(walletId);
      if (caps) {
        renderWalletCaps(caps);
      } else {
        renderMissingWalletCaps(walletId);
      }
    } catch (err) {
      const msg = err instanceof ApiClientError ? `${err.code}: ${err.detail}` : String(err);
      showAlert("Unable to load wallet caps", msg);
    }
  });

  byId<HTMLFormElement>("wallet-caps-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const walletId = byId<HTMLSelectElement>("wallet-id-select").value;
    const perSession = Number(byId<HTMLInputElement>("cap-session-input").value);
    const monthly = Number(byId<HTMLInputElement>("cap-monthly-input").value);
    try {
      const updated = await client.updateDriverWalletCaps(walletId, {
        perSessionCapAed: perSession,
        monthlyCapAed: monthly,
        autoChargeEnabled,
      });
      renderWalletCaps(updated);
      byId<HTMLElement>("wallet-caps-status").textContent =
        `Saved ${updated.walletId} v${updated.version}: ${updated.perSessionCapAed}/${updated.monthlyCapAed} AED`;
    } catch (err) {
      const msg = err instanceof ApiClientError ? `${err.code}: ${err.detail}` : String(err);
      showAlert("Wallet Cap Update Rejected", msg);
    }
  });

  byId<HTMLButtonElement>("dispatch-prop-btn").addEventListener("click", async () => {
    try {
      const summary = await client.dispatchPropagation();
      byId<HTMLElement>("ops-summary-line").textContent =
        `Dispatched ${summary.processedCount} tasks (${summary.deliveredCount} delivered, ${summary.deadLetterCount} DLQ)`;
      await refreshAllData();
    } catch (err) {
      const msg = err instanceof ApiClientError ? `${err.code}: ${err.detail}` : String(err);
      showAlert("Propagation Dispatch Failed", msg);
    }
  });

  byId<HTMLButtonElement>("receipt-close-btn").addEventListener("click", closeDrawers);
  byId<HTMLButtonElement>("revoke-cancel-btn").addEventListener("click", closeDrawers);
  byId<HTMLButtonElement>("revoke-confirm-btn").addEventListener("click", async () => {
    const phrase = byId<HTMLInputElement>("revoke-confirm-input").value.trim().toUpperCase();
    if (phrase !== "REVOKE") {
      byId<HTMLElement>("revoke-error-text").textContent = "Confirmation text must equal REVOKE.";
      return;
    }
    const reason = byId<HTMLSelectElement>("revoke-reason-select").value as
      | "USER_WITHDREW_CONSENT"
      | "DPO_ORDER"
      | "UPSTREAM_EDEVLET_REVOKED"
      | "VEHICLE_SOLD"
      | "TENANT_TERMINATED";
    try {
      await client.revokeGrant(activeRevokeGrantId, {
        reasonCode: reason,
        initiatedBy: activeMode === "driver" ? "DATA_SUBJECT" : "ADMIN",
        reasonDetail: "Driver/Operator console HITL revocation",
      });
      closeDrawers();
      await refreshAllData();
    } catch (err) {
      const msg = err instanceof ApiClientError ? `${err.code}: ${err.detail}` : String(err);
      byId<HTMLElement>("revoke-error-text").textContent = msg;
    }
  });

  byId<HTMLButtonElement>("error-retry-btn").addEventListener("click", () => {
    void refreshAllData().catch(() => {});
  });

  document.addEventListener("keydown", (ev) => {
    if (ev.key === "Escape") {
      closeDrawers();
    }
  });

  void client.getHealth().then((health) => renderHealth(health.status)).catch(() => {});
}

document.addEventListener("DOMContentLoaded", initializeUi);
