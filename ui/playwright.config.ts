import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { defineConfig } from "@playwright/test";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, "..");
const port = Number(process.env.CON_UI_E2E_PORT ?? "18091");
const baseURL = `http://127.0.0.1:${port}`;
const chromePath = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
const useLocalChrome = fs.existsSync(chromePath);
const issuer = "https://oidc.con41.local";
const audience = "evpnc-consent-decision";

function base64Url(input: Buffer | string): string {
  return Buffer.from(input)
    .toString("base64")
    .replaceAll("+", "-")
    .replaceAll("/", "_")
    .replaceAll("=", "");
}

function buildEphemeralJwtAndPublicJwk(): { publicJwkJson: string; bearerJwt: string } {
  const { publicKey, privateKey } = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = publicKey.export({ format: "jwk" }) as Record<string, string>;
  jwk.kid = "con41-e2e-rsa-1";
  jwk.use = "sig";
  jwk.alg = "RS256";

  const nowSec = Math.floor(Date.now() / 1000);
  const header = base64Url(JSON.stringify({ alg: "RS256", typ: "JWT", kid: "con41-e2e-rsa-1" }));
  const payload = base64Url(
    JSON.stringify({
      iss: issuer,
      aud: [audience],
      sub: "con41-playwright-e2e",
      tenant_id: "tenant-tr-evpnc-dryrun",
      principal_role: "ADMIN",
      scope: "ev:consent:read ev:consent:write",
      iat: nowSec,
      nbf: nowSec - 5,
      exp: nowSec + 900,
    }),
  );
  const signingInput = `${header}.${payload}`;
  const signature = crypto.sign("RSA-SHA256", Buffer.from(signingInput, "utf8"), privateKey);
  return {
    publicJwkJson: JSON.stringify(jwk),
    bearerJwt: `${signingInput}.${base64Url(signature)}`,
  };
}

const existingJwt = process.env.CON_E2E_BEARER_JWT;
const existingPubJwk = process.env.CON_E2E_PUBLIC_JWK_JSON;
const e2eKeyMaterial =
  existingJwt && existingPubJwk
    ? { bearerJwt: existingJwt, publicJwkJson: existingPubJwk }
    : buildEphemeralJwtAndPublicJwk();
process.env.CON_E2E_BEARER_JWT = e2eKeyMaterial.bearerJwt;
process.env.CON_E2E_PUBLIC_JWK_JSON = e2eKeyMaterial.publicJwkJson;

export default defineConfig({
  testDir: "./tests",
  timeout: 60_000,
  retries: 0,
  use: {
    baseURL,
    headless: true,
    launchOptions: useLocalChrome ? { executablePath: chromePath } : undefined,
  },
  webServer: {
    command: "node ui/scripts/e2e-server.mjs",
    cwd: repoRoot,
    url: `${baseURL}/actuator/health`,
    reuseExistingServer: false,
    timeout: 180_000,
    env: {
      ...process.env,
      CON_UI_E2E_PORT: String(port),
      CON_E2E_PUBLIC_JWK_JSON: e2eKeyMaterial.publicJwkJson,
      CON_E2E_ISSUER: issuer,
      CON_E2E_AUDIENCE: audience,
    },
  },
});
