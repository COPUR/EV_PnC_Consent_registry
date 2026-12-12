import http from "node:http";
import { spawn } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "../..");
const port = Number(process.env.CON_UI_E2E_PORT ?? "18091");
const pubJwkJson = process.env.CON_E2E_PUBLIC_JWK_JSON ?? "";
const issuer = process.env.CON_E2E_ISSUER ?? "https://oidc.con41.local";
const audience = process.env.CON_E2E_AUDIENCE ?? "evpnc-consent-decision";

if (!pubJwkJson) {
  throw new Error("CON_E2E_PUBLIC_JWK_JSON is required");
}

const jwksBody = JSON.stringify({ keys: [JSON.parse(pubJwkJson)] });
const jwksServer = http.createServer((req, res) => {
  if (req.url === "/jwks.json") {
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(jwksBody);
    return;
  }
  res.writeHead(404);
  res.end();
});

await new Promise((resolve) => jwksServer.listen(0, "127.0.0.1", resolve));
const jwksAddress = jwksServer.address();
const jwksPort = typeof jwksAddress === "object" && jwksAddress ? jwksAddress.port : 0;
const jwksUri = `http://127.0.0.1:${jwksPort}/jwks.json`;

const env = {
  ...process.env,
  SERVER_PORT: String(port),
  REGISTRY_DB_URL:
    "jdbc:h2:mem:con41_ui_e2e;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
  SPRING_DATASOURCE_DRIVER_CLASS_NAME: "org.h2.Driver",
  REGISTRY_DB_USERNAME: "sa",
  REGISTRY_DB_PASSWORD: "",
  CON_AUTH_ENABLED: "true",
  CON_OIDC_JWKS_URI: jwksUri,
  CON_OIDC_ISSUER_URI: issuer,
  CON_OIDC_AUDIENCE: audience,
  CON_DASHBOARD_DRY_RUN_SEED: "true",
  CON_DASHBOARD_DRY_RUN_TENANT_ID: "tenant-tr-evpnc-dryrun",
};

const child = spawn("./gradlew", ["--no-daemon", "-q", "bootE2eRun"], {
  cwd: repoRoot,
  env,
  stdio: "inherit",
});

function shutdown(signal) {
  child.kill(signal);
  jwksServer.close(() => process.exit(0));
}

process.on("SIGTERM", () => shutdown("SIGTERM"));
process.on("SIGINT", () => shutdown("SIGINT"));
child.on("exit", (code) => {
  jwksServer.close(() => process.exit(code ?? 0));
});
