import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const uiDir = path.resolve(__dirname, "..");
const repoRoot = path.resolve(uiDir, "..");
const staticDir = path.join(repoRoot, "src", "main", "resources", "static");

function transpileBrowserScript(tsPath, outJsPath, globalExportName) {
  const source = fs.readFileSync(tsPath, "utf8");
  const transpiled = ts.transpileModule(source, {
    compilerOptions: {
      target: ts.ScriptTarget.ES2022,
      module: ts.ModuleKind.CommonJS,
      removeComments: true,
    },
    fileName: path.basename(tsPath),
  });

  const body = transpiled.outputText.replace(
    /Object\.defineProperty\(exports,\s*"__esModule",\s*\{\s*value:\s*true\s*\}\);\s*/g,
    "",
  );
  const preamble = globalExportName
    ? `// Generated from ui/src/${path.basename(tsPath)} & openapi/ev-dashboard-v1.yaml — do not edit manually.\n(function (globalScope) {\n  "use strict";\n  var exports = {};\n  function require(mod) {\n    if (mod === "./client.js" || mod === "./client") return globalScope.EvPncConsentApi;\n    throw new Error("Unsupported module in browser bundle: " + mod);\n  }\n${body}\n  globalScope.${globalExportName} = exports;\n})(window);\n`
    : `// Generated from ui/src/${path.basename(tsPath)} — do not edit manually.\n(function (globalScope) {\n  "use strict";\n  var exports = {};\n  function require(mod) {\n    if (mod === "./client.js" || mod === "./client") return globalScope.EvPncConsentApi;\n    throw new Error("Unsupported module in browser bundle: " + mod);\n  }\n${body}\n})(window);\n`;

  fs.writeFileSync(outJsPath, preamble, "utf8");
  return preamble.length;
}

fs.mkdirSync(staticDir, { recursive: true });

const clientBytes = transpileBrowserScript(
  path.join(uiDir, "src", "client.ts"),
  path.join(staticDir, "client.js"),
  "EvPncConsentApi",
);
const appBytes = transpileBrowserScript(
  path.join(uiDir, "src", "app.ts"),
  path.join(staticDir, "app.js"),
  null,
);

for (const [srcRel, destName] of [
  ["styles/tokens.css", "tokens.css"],
  ["styles/dashboard.css", "dashboard.css"],
  ["index.html", "index.html"],
  ["favicon.svg", "favicon.svg"],
]) {
  fs.copyFileSync(path.join(uiDir, "src", srcRel), path.join(staticDir, destName));
}

console.log(`Built static UI bundle in ${path.relative(repoRoot, staticDir)} (client.js=${clientBytes}B, app.js=${appBytes}B)`);
