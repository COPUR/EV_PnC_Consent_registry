import type { components, paths } from "./generated/openapi.js";

export type OpenApiPath = keyof paths;
export type OperationalMetricsResponse = components["schemas"]["OperationalMetricsResponse"];
export type DashboardSummaryResponse = components["schemas"]["DashboardSummaryResponse"];
export type KpiMetric = components["schemas"]["KpiMetric"];
export type ChargerFreshnessListResponse = components["schemas"]["ChargerFreshnessListResponse"];
export type DriverWalletCapsResponse = components["schemas"]["DriverWalletCapsResponse"];
export type UpdateDriverWalletCapsRequest = components["schemas"]["UpdateDriverWalletCapsRequest"];
export type GrantResponse = components["schemas"]["GrantResponse"];
export type RevokeGrantRequest = components["schemas"]["RevokeGrantRequest"];
export type ConsentReceiptResponse = components["schemas"]["ConsentReceiptResponse"];
export type PropagationTaskResponse = components["schemas"]["PropagationTaskResponse"];
export type DispatchPropagationResponse = components["schemas"]["DispatchPropagationResponse"];
export type DecisionAuditRecordResponse = components["schemas"]["DecisionAuditRecordResponse"];
export type RightsRequestResponse = components["schemas"]["RightsRequestResponse"];
export type ApiProblemResponse = components["schemas"]["ApiProblemResponse"];
export type ActuatorHealthResponse = components["schemas"]["ActuatorHealthResponse"];

export class ApiClientError extends Error {
  readonly status: number;
  readonly code: string;
  readonly detail: string;
  readonly correlationId: string;

  constructor(status: number, code: string, detail: string, correlationId: string) {
    super(detail);
    this.name = "ApiClientError";
    this.status = status;
    this.code = code;
    this.detail = detail;
    this.correlationId = correlationId;
  }
}

export interface ClientSessionContext {
  accessToken: string;
  tenantId: string;
}

function nonZeroHex(byteLength: number): string {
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

export function buildTraceparent(): string {
  return `00-${nonZeroHex(16)}-${nonZeroHex(8)}-01`;
}

export function buildIdempotencyKey(prefix: string): string {
  return `${prefix}-${nonZeroHex(8)}`;
}

export class EvPncDashboardClient {
  private readonly baseUrl: string;
  private readonly fetcher: typeof fetch;
  private session: ClientSessionContext;

  constructor(baseUrl = "", fetcher?: typeof fetch) {
    this.baseUrl = baseUrl.replace(/\/$/, "");
    this.fetcher = fetcher ?? globalThis.fetch.bind(globalThis);
    this.session = {
      accessToken: "",
      tenantId: "tenant-tr-evpnc-dryrun",
    };
  }

  setSession(next: Partial<ClientSessionContext>): void {
    this.session = { ...this.session, ...next };
  }

  getSession(): Readonly<ClientSessionContext> {
    return this.session;
  }

  async getHealth(): Promise<ActuatorHealthResponse> {
    return this.requestJson<"/actuator/health", ActuatorHealthResponse>(
      "/actuator/health",
      "/actuator/health",
      { method: "GET", requireAuth: false, requireTenant: false },
    );
  }

  async getOperationalMetrics(): Promise<OperationalMetricsResponse> {
    return this.requestJson<"/api/v1/metrics", OperationalMetricsResponse>(
      "/api/v1/metrics",
      "/api/v1/metrics",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async getDashboardSummary(): Promise<DashboardSummaryResponse> {
    return this.requestJson<"/api/v1/dashboard/summary", DashboardSummaryResponse>(
      "/api/v1/dashboard/summary",
      "/api/v1/dashboard/summary",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async getChargerFreshness(): Promise<ChargerFreshnessListResponse> {
    return this.requestJson<"/api/v1/telemetry/chargers/freshness", ChargerFreshnessListResponse>(
      "/api/v1/telemetry/chargers/freshness",
      "/api/v1/telemetry/chargers/freshness",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async getDriverWalletCaps(walletId: string): Promise<DriverWalletCapsResponse> {
    const resolved = `/api/v1/driver/wallet-caps/${encodeURIComponent(walletId)}`;
    return this.requestJson<"/api/v1/driver/wallet-caps/{walletId}", DriverWalletCapsResponse>(
      "/api/v1/driver/wallet-caps/{walletId}",
      resolved,
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async updateDriverWalletCaps(
    walletId: string,
    payload: UpdateDriverWalletCapsRequest,
    idempotencyKey = buildIdempotencyKey("idem-caps"),
  ): Promise<DriverWalletCapsResponse> {
    const resolved = `/api/v1/driver/wallet-caps/${encodeURIComponent(walletId)}`;
    return this.requestJson<"/api/v1/driver/wallet-caps/{walletId}", DriverWalletCapsResponse>(
      "/api/v1/driver/wallet-caps/{walletId}",
      resolved,
      {
        method: "PUT",
        body: JSON.stringify(payload),
        idempotencyKey,
        requireAuth: true,
        requireTenant: true,
      },
    );
  }

  async listGrants(): Promise<GrantResponse[]> {
    return this.requestJson<"/api/v1/grants", GrantResponse[]>(
      "/api/v1/grants",
      "/api/v1/grants",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async getGrantReceipt(grantId: string): Promise<ConsentReceiptResponse> {
    const resolved = `/api/v1/grants/${encodeURIComponent(grantId)}/receipt`;
    return this.requestJson<"/api/v1/grants/{grantId}/receipt", ConsentReceiptResponse>(
      "/api/v1/grants/{grantId}/receipt",
      resolved,
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async revokeGrant(
    grantId: string,
    payload: RevokeGrantRequest,
    idempotencyKey = buildIdempotencyKey("idem-revoke"),
  ): Promise<GrantResponse> {
    const resolved = `/api/v1/grants/${encodeURIComponent(grantId)}/revoke`;
    return this.requestJson<"/api/v1/grants/{grantId}/revoke", GrantResponse>(
      "/api/v1/grants/{grantId}/revoke",
      resolved,
      {
        method: "POST",
        body: JSON.stringify(payload),
        idempotencyKey,
        requireAuth: true,
        requireTenant: true,
      },
    );
  }

  async listPropagationTasks(): Promise<PropagationTaskResponse[]> {
    return this.requestJson<"/api/v1/propagation/tasks", PropagationTaskResponse[]>(
      "/api/v1/propagation/tasks",
      "/api/v1/propagation/tasks",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async dispatchPropagation(hubId?: string): Promise<DispatchPropagationResponse> {
    return this.requestJson<"/api/v1/propagation/dispatch", DispatchPropagationResponse>(
      "/api/v1/propagation/dispatch",
      "/api/v1/propagation/dispatch",
      {
        method: "POST",
        body: JSON.stringify(hubId ? { hubId } : {}),
        idempotencyKey: buildIdempotencyKey("idem-prop"),
        requireAuth: true,
        requireTenant: true,
      },
    );
  }

  async listDecisionAudit(): Promise<DecisionAuditRecordResponse[]> {
    return this.requestJson<"/api/v1/decisions/audit", DecisionAuditRecordResponse[]>(
      "/api/v1/decisions/audit",
      "/api/v1/decisions/audit",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  async listRightsRequests(): Promise<RightsRequestResponse[]> {
    return this.requestJson<"/api/v1/rights/requests", RightsRequestResponse[]>(
      "/api/v1/rights/requests",
      "/api/v1/rights/requests",
      { method: "GET", requireAuth: true, requireTenant: true },
    );
  }

  private async requestJson<TPath extends OpenApiPath, TResult>(
    _pathTemplate: TPath,
    resolvedPath: string,
    opts: {
      method: "GET" | "POST" | "PUT";
      body?: string;
      idempotencyKey?: string;
      requireAuth: boolean;
      requireTenant: boolean;
    },
  ): Promise<TResult> {
    const headers: Record<string, string> = {
      Accept: "application/json",
      "X-Correlation-Id": `corr-${nonZeroHex(6)}`,
    };
    if (opts.requireTenant) {
      headers["X-Tenant-Id"] = this.session.tenantId;
    }
    if (this.session.accessToken.trim().length > 0) {
      headers.Authorization = `Bearer ${this.session.accessToken.trim()}`;
    } else if (opts.requireAuth) {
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
      let problem: Partial<ApiProblemResponse> | null = null;
      try {
        problem = (await response.json()) as Partial<ApiProblemResponse>;
      } catch {
        problem = null;
      }
      throw new ApiClientError(
        response.status,
        problem?.code ?? `HTTP_${response.status}`,
        problem?.detail ?? `Request failed with HTTP ${response.status}`,
        problem?.correlationId ?? "",
      );
    }
    return (await response.json()) as TResult;
  }
}
