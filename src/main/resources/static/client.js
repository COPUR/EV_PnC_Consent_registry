// Generated from ui/src/client.ts & openapi/ev-dashboard-v1.yaml — do not edit manually.
(function (globalScope) {
  "use strict";
  var exports = {};
  function require(mod) {
    if (mod === "./client.js" || mod === "./client") return globalScope.EvPncConsentApi;
    throw new Error("Unsupported module in browser bundle: " + mod);
  }
"use strict";
exports.EvPncDashboardClient = exports.ApiClientError = void 0;
exports.buildTraceparent = buildTraceparent;
exports.buildIdempotencyKey = buildIdempotencyKey;
class ApiClientError extends Error {
    status;
    code;
    detail;
    correlationId;
    constructor(status, code, detail, correlationId) {
        super(detail);
        this.name = "ApiClientError";
        this.status = status;
        this.code = code;
        this.detail = detail;
        this.correlationId = correlationId;
    }
}
exports.ApiClientError = ApiClientError;
function nonZeroHex(byteLength) {
    if (typeof globalThis.crypto === "undefined" || typeof globalThis.crypto.getRandomValues !== "function") {
        throw new Error("Secure Web Crypto API (crypto.getRandomValues) is required");
    }
    const bytes = new Uint8Array(byteLength);
    for (let attempt = 0; attempt < 5; attempt += 1) {
        globalThis.crypto.getRandomValues(bytes);
        if (!bytes.every((b) => b === 0)) {
            return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
        }
    }
    throw new Error("Failed to generate non-zero cryptographic random bytes");
}
function buildTraceparent() {
    return `00-${nonZeroHex(16)}-${nonZeroHex(8)}-01`;
}
function buildIdempotencyKey(prefix) {
    return `${prefix}-${nonZeroHex(8)}`;
}
class EvPncDashboardClient {
    baseUrl;
    fetcher;
    session;
    constructor(baseUrl = "", fetcher) {
        this.baseUrl = baseUrl.replace(/\/$/, "");
        this.fetcher = fetcher ?? globalThis.fetch.bind(globalThis);
        this.session = {
            accessToken: "",
            tenantId: "tenant-tr-evpnc-dryrun",
        };
    }
    setSession(next) {
        this.session = { ...this.session, ...next };
    }
    getSession() {
        return this.session;
    }
    async getHealth() {
        return this.requestJson("/actuator/health", "/actuator/health", { method: "GET", requireAuth: false, requireTenant: false });
    }
    async getOperationalMetrics() {
        return this.requestJson("/api/v1/metrics", "/api/v1/metrics", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async getDashboardSummary() {
        return this.requestJson("/api/v1/dashboard/summary", "/api/v1/dashboard/summary", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async getChargerFreshness() {
        return this.requestJson("/api/v1/telemetry/chargers/freshness", "/api/v1/telemetry/chargers/freshness", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async getDriverWalletCaps(walletId) {
        const resolved = `/api/v1/driver/wallet-caps/${encodeURIComponent(walletId)}`;
        return this.requestJson("/api/v1/driver/wallet-caps/{walletId}", resolved, { method: "GET", requireAuth: true, requireTenant: true });
    }
    async updateDriverWalletCaps(walletId, payload, idempotencyKey = buildIdempotencyKey("idem-caps")) {
        const resolved = `/api/v1/driver/wallet-caps/${encodeURIComponent(walletId)}`;
        return this.requestJson("/api/v1/driver/wallet-caps/{walletId}", resolved, {
            method: "PUT",
            body: JSON.stringify(payload),
            idempotencyKey,
            requireAuth: true,
            requireTenant: true,
        });
    }
    async listGrants() {
        return this.requestJson("/api/v1/grants", "/api/v1/grants", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async getGrantReceipt(grantId) {
        const resolved = `/api/v1/grants/${encodeURIComponent(grantId)}/receipt`;
        return this.requestJson("/api/v1/grants/{grantId}/receipt", resolved, { method: "GET", requireAuth: true, requireTenant: true });
    }
    async revokeGrant(grantId, payload, idempotencyKey = buildIdempotencyKey("idem-revoke")) {
        const resolved = `/api/v1/grants/${encodeURIComponent(grantId)}/revoke`;
        return this.requestJson("/api/v1/grants/{grantId}/revoke", resolved, {
            method: "POST",
            body: JSON.stringify(payload),
            idempotencyKey,
            requireAuth: true,
            requireTenant: true,
        });
    }
    async listPropagationTasks() {
        return this.requestJson("/api/v1/propagation/tasks", "/api/v1/propagation/tasks", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async dispatchPropagation(hubId) {
        return this.requestJson("/api/v1/propagation/dispatch", "/api/v1/propagation/dispatch", {
            method: "POST",
            body: JSON.stringify(hubId ? { hubId } : {}),
            idempotencyKey: buildIdempotencyKey("idem-prop"),
            requireAuth: true,
            requireTenant: true,
        });
    }
    async listDecisionAudit() {
        return this.requestJson("/api/v1/decisions/audit", "/api/v1/decisions/audit", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async listRightsRequests() {
        return this.requestJson("/api/v1/rights/requests", "/api/v1/rights/requests", { method: "GET", requireAuth: true, requireTenant: true });
    }
    async requestJson(_pathTemplate, resolvedPath, opts) {
        const headers = {
            Accept: "application/json",
            "X-Correlation-Id": `corr-${nonZeroHex(6)}`,
        };
        if (opts.requireTenant) {
            headers["X-Tenant-Id"] = this.session.tenantId;
        }
        if (this.session.accessToken.trim().length > 0) {
            headers.Authorization = `Bearer ${this.session.accessToken.trim()}`;
        }
        else if (opts.requireAuth) {
            throw new ApiClientError(401, "SESSION_TOKEN_REQUIRED", "Enter a Bearer JWT to load telemetry.", "");
        }
        if (opts.method !== "GET") {
            headers["Content-Type"] = "application/json";
            headers.traceparent = buildTraceparent();
            if (opts.idempotencyKey) {
                headers["Idempotency-Key"] = opts.idempotencyKey;
            }
        }
        const response = await this.fetcher(`${this.baseUrl}${resolvedPath}`, {
            method: opts.method,
            headers,
            body: opts.body,
        });
        if (!response.ok) {
            let problem = null;
            try {
                problem = (await response.json());
            }
            catch {
                problem = null;
            }
            throw new ApiClientError(response.status, problem?.code ?? `HTTP_${response.status}`, problem?.detail ?? `Request failed with HTTP ${response.status}`, problem?.correlationId ?? "");
        }
        return (await response.json());
    }
}
exports.EvPncDashboardClient = EvPncDashboardClient;

  globalScope.EvPncConsentApi = exports;
})(window);
