import path from "node:path";
import { fileURLToPath } from "node:url";
import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EVIDENCE_DIR = path.resolve(__dirname, "../../docs/evidence/con-41");
const BEARER_JWT = process.env.CON_E2E_BEARER_JWT ?? "";
const DRIVER_JWT = process.env.CON_E2E_DRIVER_JWT ?? "";

async function connectSession(page: Page, token = BEARER_JWT): Promise<void> {
  expect(token.length, "E2E Bearer JWT must be populated by playwright.config.ts").toBeGreaterThan(20);
  await page.locator("#session-token-input").fill(token);
  await page.locator("#connect-session-btn").click();
  await expect(page.locator("#badge-auth-status")).toHaveText("SESSION ACTIVE");
  await expect(page.locator("#kpi-grid .kpi-card")).toHaveCount(5);
}

async function assertNoHorizontalOverflow(page: Page, width: number): Promise<void> {
  const overflow = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }));
  expect(overflow.scrollWidth, `Horizontal overflow at ${width}px`).toBeLessThanOrEqual(overflow.innerWidth);
}

async function assertTouchTargetsAtLeast44(page: Page): Promise<void> {
  const failures = await page.evaluate(() => {
    const els = Array.from(document.querySelectorAll("button, a[href], input, select, textarea, summary"));
    const small: Array<{ tag: string; id: string; text: string; w: number; h: number }> = [];
    for (const node of els) {
      const el = node as HTMLElement;
      if (el.closest("[hidden]")) continue;
      const style = window.getComputedStyle(el);
      if (style.display === "none" || style.visibility === "hidden") continue;
      const rect = el.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) continue;
      if (rect.width < 43.5 || rect.height < 43.5) {
        small.push({
          tag: el.tagName.toLowerCase(),
          id: el.id,
          text: (el.textContent ?? "").trim().slice(0, 32),
          w: Math.round(rect.width * 10) / 10,
          h: Math.round(rect.height * 10) / 10,
        });
      }
    }
    return small;
  });
  expect(failures, "All visible interactive controls must measure >= 44x44px").toEqual([]);
}

async function assertAxeWcag22AA(page: Page, label: string): Promise<void> {
  const results = await new AxeBuilder({ page })
    .withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"])
    .analyze();
  const violations = results.violations.filter(
    (v) => v.impact === "critical" || v.impact === "serious" || v.impact === "moderate",
  );
  expect(violations, `axe WCAG 2.2 AA violations (${label}): ${JSON.stringify(violations, null, 2)}`).toEqual([]);
}

test.describe("CON-41 EV PnC Dashboard Responsive & WCAG 2.2 AA Verification", () => {
  test("desktop 1280px & 1440px light/dark, KPI info popover, wallet cap save, receipt & HITL revoke", async ({
    page,
  }) => {
    const browserErrors: string[] = [];
    page.on("pageerror", (err) => browserErrors.push(`pageerror: ${err.message}`));
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        browserErrors.push(`console.error: ${msg.text()}`);
      }
    });

    await page.setViewportSize({ width: 1280, height: 800 });
    const homeResponse = await page.goto("/");
    expect(homeResponse?.status()).toBe(200);
    const hdrs = homeResponse?.headers() ?? {};
    expect(hdrs["content-security-policy"]).toContain("default-src 'none'");
    expect(hdrs["content-security-policy"]).not.toContain("'unsafe-inline'");
    expect(hdrs["x-frame-options"]).toBe("DENY");
    expect(hdrs["x-content-type-options"]).toBe("nosniff");
    expect(hdrs["referrer-policy"]).toBe("no-referrer");
    expect(hdrs["cache-control"]).toContain("no-store");

    await expect(page.locator("#badge-dry-run")).toHaveText("DRY-RUN");
    await expect(page.locator("#badge-publishing")).toHaveText("PUBLISHING OFF");
    await expect(page.locator("#health-avail")).toContainText("UP");

    await connectSession(page);
    await expect(page.locator("#health-test-summary")).toContainText("PASS");

    const themeToggle = page.locator("#theme-toggle");
    if ((await page.locator("html").getAttribute("data-theme")) === "dark") {
      await themeToggle.click();
    }
    await expect(page.locator("html")).toHaveAttribute("data-theme", "light");
    await expect(page.locator("#grants-table-wrap")).toBeVisible();
    await expect(page.locator("#grants-card-list")).toBeHidden();

    await assertNoHorizontalOverflow(page, 1280);
    await assertTouchTargetsAtLeast44(page);

    // Click Info [i] button (no hover-only!)
    const infoBtn = page.locator("#kpi-grid .kpi-card button").first();
    await expect(infoBtn).toHaveAttribute("aria-expanded", "false");
    await infoBtn.click();
    await expect(infoBtn).toHaveAttribute("aria-expanded", "true");

    await assertAxeWcag22AA(page, "desktop-1280-light");
    await page.screenshot({ path: path.join(EVIDENCE_DIR, "desktop-1280-light.png"), fullPage: true });

    // Dark mode screenshot & axe check
    await themeToggle.click();
    await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
    await assertAxeWcag22AA(page, "desktop-1280-dark");
    await page.screenshot({ path: path.join(EVIDENCE_DIR, "desktop-1280-dark.png"), fullPage: true });

    // Wide 1440px & Tablet 768px overflow, touch targets, and axe WCAG 2.2 AA check (Light & Dark)
    await page.setViewportSize({ width: 1440, height: 900 });
    await assertNoHorizontalOverflow(page, 1440);
    await assertTouchTargetsAtLeast44(page);
    await assertAxeWcag22AA(page, "desktop-1440-dark");
    await themeToggle.click();
    await expect(page.locator("html")).toHaveAttribute("data-theme", "light");
    await assertAxeWcag22AA(page, "desktop-1440-light");
    await page.setViewportSize({ width: 768, height: 1024 });
    await assertNoHorizontalOverflow(page, 768);
    await assertTouchTargetsAtLeast44(page);
    await assertAxeWcag22AA(page, "tablet-768-light");
    await themeToggle.click();
    await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
    await assertNoHorizontalOverflow(page, 768);
    await assertAxeWcag22AA(page, "tablet-768-dark");

    // Return to 1280px & verify interactive wallet cap update + ISO receipt modal + Escape close
    await page.setViewportSize({ width: 1280, height: 800 });
    await page.locator("#cap-session-input").fill("175.00");
    await page.locator("#save-caps-btn").click();
    await expect(page.locator("#wallet-caps-status")).toContainText("175/1200 AED");

    await page.locator("#grants-tbody .btn-receipt").first().click();
    await expect(page.locator("#receipt-drawer")).toBeVisible();
    await expect(page.locator("#receipt-json-pre")).toContainText("ISO/IEC TS 27560:2023");
    await page.keyboard.press("Escape");
    await expect(page.locator("#receipt-drawer")).toBeHidden();
    expect(browserErrors, "Zero browser console/page/CSP errors permitted").toEqual([]);
  });

  test("mobile 360px card layout, bottom nav, touch targets >= 44px, dark/light & axe AA", async ({ page }) => {
    const mobileErrors: string[] = [];
    page.on("pageerror", (err) => mobileErrors.push(`pageerror: ${err.message}`));
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        mobileErrors.push(`console.error: ${msg.text()}`);
      }
    });

    await page.setViewportSize({ width: 360, height: 800 });
    await page.goto("/");

    await connectSession(page);
    await expect(page.locator("#health-test-summary")).toContainText("PASS");

    const themeToggle = page.locator("#theme-toggle");
    if ((await page.locator("html").getAttribute("data-theme")) === "dark") {
      await themeToggle.click();
    }
    await expect(page.locator("html")).toHaveAttribute("data-theme", "light");
    await expect(page.locator(".bottom-nav")).toBeVisible();
    await expect(page.locator("#grants-card-list")).toBeVisible();
    await expect(page.locator("#grants-table-wrap")).toBeHidden();

    await assertNoHorizontalOverflow(page, 360);
    await assertTouchTargetsAtLeast44(page);
    await assertAxeWcag22AA(page, "mobile-360-light");
    await page.screenshot({ path: path.join(EVIDENCE_DIR, "mobile-360-light.png"), fullPage: true });

    // Toggle dark theme & switch mobile tab to Consents to verify MobileCardList + HITL Revoke drawer
    await themeToggle.click();
    await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
    await page.locator('.bottom-nav button[data-nav="consents"]').click();
    const consentOverlap = await page.evaluate(() => {
      const topbarRect = document.querySelector(".topbar")?.getBoundingClientRect();
      const headingRect = document.getElementById("consents-heading")?.getBoundingClientRect();
      return Boolean(topbarRect && headingRect && topbarRect.bottom > headingRect.top && topbarRect.top <= headingRect.top);
    });
    expect(consentOverlap, "Mobile topbar must never obscure #consents-heading").toBe(false);
    await assertNoHorizontalOverflow(page, 360);
    await assertAxeWcag22AA(page, "mobile-360-dark");
    await page.screenshot({ path: path.join(EVIDENCE_DIR, "mobile-360-dark.png"), fullPage: true });

    // Open HITL Revoke drawer on mobile & confirm Escape closes cleanly, then submit REVOKE in operator flow
    await page.locator("#grants-card-list .btn-revoke:not([disabled])").first().click();
    await expect(page.locator("#revoke-drawer")).toBeVisible();
    await assertNoHorizontalOverflow(page, 360);
    await page.keyboard.press("Escape");
    await expect(page.locator("#revoke-drawer")).toBeHidden();
    await page.locator("#grants-card-list .btn-revoke:not([disabled])").first().click();
    await page.locator("#revoke-confirm-input").fill("REVOKE");
    await page.locator("#revoke-confirm-btn").click();
    await expect(page.locator("#revoke-drawer")).toBeHidden();
    await expect(page.locator("#kpi-grid .kpi-card").first()).toContainText("8 grants");
    await expect(page.locator("#kpi-grid .kpi-card").first()).toContainText("DataAct");
    expect(mobileErrors, "Zero mobile browser console/page/CSP errors permitted").toEqual([]);
  });

  test("driver JWT login degrades operator panels cleanly without errors", async ({ page }) => {
    const driverErrors: string[] = [];
    page.on("pageerror", (err) => driverErrors.push(`pageerror: ${err.message}`));

    await page.setViewportSize({ width: 1280, height: 800 });
    await page.goto("/");
    await connectSession(page, DRIVER_JWT);
    await expect(page.locator("#view-mode-select")).toHaveValue("driver");
    await expect(page.locator("#section-wallet-caps")).toBeVisible();
    await expect(page.locator("#section-ops")).toBeHidden();
    await expect(page.locator("#error-banner")).toBeHidden();
    expect(driverErrors).toEqual([]);
  });

  test("fresh tenant with no saved wallet caps (404) still connects cleanly without error banner", async ({
    page,
  }) => {
    const freshErrors: string[] = [];
    page.on("pageerror", (err) => freshErrors.push(`pageerror: ${err.message}`));

    await page.route("**/api/v1/driver/wallet-caps/*", async (route) => {
      await route.fulfill({
        status: 404,
        contentType: "application/problem+json",
        body: JSON.stringify({
          type: "https://errors.evpnc.example/wallet-caps-not-found",
          title: "Not Found",
          status: 404,
          code: "WALLET_CAPS_NOT_FOUND",
          detail: "No PnC contract wallet cap profile found",
        }),
      });
    });

    await page.setViewportSize({ width: 1280, height: 800 });
    await page.goto("/");
    await connectSession(page);
    await expect(page.locator("#wallet-caps-status")).toContainText("No spend-cap profile saved yet");
    await expect(page.locator("#error-banner")).toBeHidden();
    expect(freshErrors).toEqual([]);
  });
});
