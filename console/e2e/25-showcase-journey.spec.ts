import { expect, test, type Page } from "@playwright/test";

// Background work (signing, read-back) is polled; on a slow host the same E2E_TIMEOUT_SCALE as playwright.config applies.
const SCALE = Math.max(1, Number(process.env.E2E_TIMEOUT_SCALE ?? "1") || 1);

/**
 * Showcase remediation (F1 to F8): the complete demonstration in one real sandbox, in the order a
 * presenter walks it, at 1440x900. Synthetic data only. Every assertion reads persisted application
 * state: nothing here is a mock.
 *
 *  1 claim marked asserted   2 original evidence and provenance   3 planted defects found by tests
 *  4 human decision, signed  5 investigation                      6 revised identity export (new version)
 *  7 reassessment with a real comparison   8 history of both runs   9 signature verification
 *  10 replay equivalent      11 AI explanation with citations, verdict unchanged
 */

test.use({ viewport: { width: 1440, height: 900 } });

async function persona(page: Page, key: string, who: string) {
  await page.getByTestId("persona-switch").selectOption(key);
  await expect(page.getByTestId("whoami")).toContainText(who);
}

let parRun = "";
let uarRun = "";

test.describe.serial("the showcase journey, F1 to F8, in a real sandbox", () => {
  let page: Page;
  test.beforeAll(async ({ browser }) => {
    page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  });
  test.afterAll(async () => {
    await page.context().close();
  });

  test("F6: the tour is docked at the side and does not cover the content at 1440x900", async () => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" });
    await page.getByTestId("start-demo").click();
    await expect(page).toHaveURL(/\/dashboard\?tour=1/, { timeout: 120_000 });
    const tour = page.getByTestId("guided-tour");
    await expect(tour).toBeVisible();
    const t = (await tour.boundingBox())!;
    expect(t.width).toBeLessThanOrEqual(340);
    expect(t.x).toBeGreaterThan(1000); // docked on the right, not a bottom sheet
    // The main content ends where the tour begins: nothing essential is underneath it.
    const main = (await page.locator("main").boundingBox())!;
    expect(main.x + main.width).toBeLessThanOrEqual(t.x + 1);
    // It can be hidden and reopened from the demonstration bar, and the content reflows.
    await page.getByRole("button", { name: /Hide the guided tour/ }).click();
    await expect(tour).toBeHidden();
    const wide = (await page.locator("main").boundingBox())!;
    expect(wide.width).toBeGreaterThan(main.width);
    await page.getByRole("button", { name: "Guided tour" }).click();
    await expect(tour).toBeVisible();
    for (const id of ["identity-change", "reassess", "uar-tests"]) {
      await expect(page.getByTestId(`tour-step-${id}`)).toBeVisible();
    }
    await expect(page.getByTestId("tour-step-uar-tests")).toContainText(/Morgan Ellis/);
  });

  test("1 and F8: the claims are asserted, not verified, and the scope reads correctly", async () => {
    await page.getByRole("button", { name: /Hide the guided tour/ }).click();
    await page.goto("/assurance", { waitUntil: "networkidle" });
    await page.getByRole("tab", { name: /Assessments/ }).click();
    const rows = page.getByTestId("assessments-table");
    await expect(rows.getByTestId("asserted-badge")).toHaveCount(2);
    const uar = rows.locator("tr", { hasText: "UAR-2026-Q4" });
    await expect(uar.getByTestId("claims-and-scope")).toContainText("5 claims");
    await expect(uar.getByTestId("claims-and-scope")).toContainText("7 accounts declared in scope");
    const par = rows.locator("tr", { hasText: "PAR-2026-Q4" });
    await expect(par.getByTestId("claims-and-scope")).toContainText("1 privileged account reviewed");
    // The claim itself can be read, as a claim.
    await par.getByTestId("view-assessment-PAR-2026-Q4").click();
    const viewer = page.getByTestId("assessment-viewer");
    await expect(viewer).toContainText("GRC Copilot");
    await expect(viewer).toContainText("Asserted · not verified");
    await expect(viewer.getByTestId("assessment-claims")).toContainText("No leaver holds privileged access");
    await expect(viewer.getByTestId("assessment-hash")).toBeVisible();
    await page.keyboard.press("Escape");
  });

  test("2 and F4: original evidence opens read-only with its provenance and a verified hash", async () => {
    await page.getByRole("tab", { name: /Evidence/ }).click();
    const table = page.getByTestId("evidence-table");
    const row = table.locator("tr", { hasText: "par-2026-q4-ai-signoff" });
    await row.getByRole("button", { name: /View content/ }).click();
    const v = page.getByTestId("evidence-viewer");
    await expect(v.getByTestId("evidence-content")).toContainText("SYNTHETIC DEMONSTRATION DATA");
    await expect(v.getByTestId("evidence-content")).toContainText("Conclusion: PASSED");
    await expect(v.getByTestId("evidence-hash-verified")).toBeVisible();
    await expect(v).toContainText("synthetic-grc");
    // The hash shown in the viewer is the hash in the list.
    const shown = (await v.getByTestId("evidence-viewer-hash").innerText()).trim();
    expect(shown.length).toBeGreaterThan(8);
    await expect(row).toContainText(shown.slice(0, 8));
    // Read-only: there is nothing to edit, replace or delete in the viewer.
    await expect(v.locator("input, textarea, [contenteditable='true']")).toHaveCount(0);
    await expect(v.getByRole("button", { name: /edit|replace|delete|upload/i })).toHaveCount(0);
    await page.keyboard.press("Escape");
    // The identity export the tests used, as imported (version 1, the leaver's account enabled).
    await table.locator("tr", { hasText: "idp-export-PAR-2026-Q4" }).getByRole("button", { name: /View content/ }).click();
    await expect(page.getByTestId("evidence-content")).toContainText(/arivera,E2002,ENABLED,true/);
    await page.keyboard.press("Escape");
  });

  test("3 and F1: the tests find the planted defects, including a certified leaver (AR-06)", async () => {
    await page.getByRole("tab", { name: /Runs/ }).click();
    const links = await page.locator("a[href*='/assurance/runs/']").evaluateAll((a) => a.map((x) => x.getAttribute("href")!));
    for (const href of [...new Set(links)]) {
      await page.goto(href, { waitUntil: "networkidle" });
      const body = await page.locator("main").innerText();
      if (/AR-03/.test(body)) uarRun = href.split("/").pop()!;
      else parRun = href.split("/").pop()!;
    }
    expect(parRun && uarRun).toBeTruthy();

    await page.goto(`/assurance/runs/${parRun}`);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("tests-table").locator("tr", { hasText: "PA-03" })).toContainText("fail");
    await expect(page.getByTestId("findings-table")).toContainText("arivera");

    await page.goto(`/assurance/runs/${uarRun}`);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    const tests = page.getByTestId("tests-table");
    for (const id of ["AR-03", "AR-04", "AR-05", "AR-06"]) {
      await expect(tests.locator("tr", { hasText: id })).toContainText("fail");
    }
    await expect(tests.locator("tr", { hasText: "AR-07" })).toContainText("pass");
    // AR-06's finding is about the leaver certified AFTER they had left: Morgan Ellis's account.
    const findings = page.getByTestId("findings-table");
    await expect(findings.locator("tr", { hasText: "AR-06" })).toContainText("mellis");
    await expect(findings.locator("tr", { hasText: "AR-06" })).toContainText(/although its holder/);
    // Alex Rivera left after the decisions: no AR-06 finding for arivera.
    await expect(findings.locator("tr", { hasText: "AR-06" })).not.toContainText("arivera");
  });

  test("4, 9 and F5: the approver records a signed decision and can verify its signature", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    await persona(page, "approver", "Hannah Brooks");
    await page.goto(`/assurance/runs/${parRun}`);
    await page.getByTestId("review-disposition").selectOption("QUALIFY");
    await page.getByTestId("review-reason").fill("Qualified: the leaver's account is a confirmed discrepancy; remediation is under way");
    await page.getByTestId("submit-review").click();
    const reviews = page.getByTestId("reviews-table");
    await expect(reviews).toContainText(/qualify/i);
    // Signing is asynchronous (a signer drains the outbox), so a first verification may read "Signing pending".
    // Re-verify until the signature is in; the point of F5 is that the approver is authorised to ask.
    await expect(async () => {
      await reviews.getByRole("button", { name: /verify/i }).click();
      await expect(reviews).toContainText(/Signature valid/i, { timeout: 4000 });
    }).toPass({ timeout: 60_000 * SCALE, intervals: [1000, 2000, 4000] });
    await expect(reviews).not.toContainText(/Not authorised/i);
  });

  test("F8: a persona sees which pages its role cannot open, and what they need", async () => {
    await persona(page, "analyst", "Priya Raman");
    for (const id of ["nav-audit", "nav-integrations", "nav-ai settings"]) {
      await expect(page.getByTestId(`${id}-unavailable`)).toBeVisible();
    }
    await expect(page.getByTestId("nav-audit-unavailable")).toContainText(/administrator or auditor/);
    await expect(page.getByTestId("nav-assurance")).toBeVisible();
    await persona(page, "auditor", "Alicia Moreno");
    await expect(page.getByTestId("nav-audit")).toBeVisible();
    await expect(page.getByTestId("nav-audit-unavailable")).toHaveCount(0);
    // The navigation is not what protects the page: the API still refuses a direct visit by the analyst.
    await persona(page, "analyst", "Priya Raman");
    await page.goto("/audit");
    await expect(page.getByTestId("forbidden-panel")).toBeVisible();
    await page.goto("/evidence");
    await expect(page.getByTestId("nav-evidence")).toContainText("Recorded evidence");
  });

  test("5: the investigation opened from the finding shows why and from where", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    await page.getByTestId("open-investigation-1").click();
    await expect(page).toHaveURL(/\/assurance\/investigations\/[0-9a-f-]{36}/);
    await expect(page.getByTestId("narrative")).toBeVisible();
    await expect(page.getByTestId("linked-findings")).toContainText(/arivera|discrepancy/i);
  });

  test("11: the AI explanation cites the run's facts and does not change the verdict", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    await page.getByTestId("request-explanation").click();
    const panel = page.getByTestId("assurance-explanation");
    await expect(panel.getByTestId("explain-facts")).toBeVisible({ timeout: 90_000 });
    await expect(page.getByText("AI-generated, explanatory only")).toBeVisible();
    await expect(panel.getByTestId("explain-facts").locator("[data-testid^='cite-T']").first()).toBeVisible();
    await page.reload();
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
  });

  test("6 and F2: the revised identity export is stored as a NEW evidence version; nothing old changes", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    const beforeTests = await page.getByTestId("tests-table").innerText();
    await page.goto("/harness");
    await page.getByTestId("publish-identity-change").click();
    await expect(page.getByText(/Revised identity export published as a new evidence version/)).toBeVisible();
    await page.goto("/assurance");
    await page.getByRole("tab", { name: /Evidence/ }).click();
    const table = page.getByTestId("evidence-table");
    const idp = table.locator("tr", { hasText: "idp-export-PAR-2026-Q4" });
    await expect(idp).toHaveCount(2);
    await expect(idp.filter({ hasText: "v1" })).toHaveCount(1);
    await expect(idp.filter({ hasText: "v2" })).toHaveCount(1);
    // v1 is untouched (leaver enabled); v2 reports the account disabled.
    await idp.filter({ hasText: "v1" }).getByRole("button", { name: /View content/ }).click();
    await expect(page.getByTestId("evidence-content")).toContainText(/arivera,E2002,ENABLED,true/);
    await page.keyboard.press("Escape");
    await idp.filter({ hasText: "v2" }).getByRole("button", { name: /View content/ }).click();
    await expect(page.getByTestId("evidence-content")).toContainText(/arivera,E2002,DISABLED,true/);
    await page.keyboard.press("Escape");
    // The original run is now stale, and its recorded result is exactly as it was.
    await page.goto(`/assurance/runs/${parRun}`);
    await expect(page.getByTestId("currency-state")).toContainText(/stale/i);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    expect(await page.getByTestId("tests-table").innerText()).toBe(beforeTests);
    await expect(page.getByTestId("reviews-table")).toContainText(/qualify/i);
  });

  test("7, 8 and F3: the reassessment really changes the result and the comparison is readable", async () => {
    await persona(page, "analyst", "Priya Raman");
    await page.goto(`/assurance/runs/${parRun}`);
    await page.getByTestId("reassess-reason").fill("The administrator disabled the leaver's privileged account");
    await page.getByTestId("reassess-run").click();
    await expect(page).not.toHaveURL(new RegExp(parRun));
    // The new run: the same deterministic tests over the new evidence. The critical finding about the
    // leaver's account is gone (PA-03 passes); a lesser one appears (PA-05: the AI review still declares
    // one privileged account, the revised identity data has no enabled one). Honest, not a clean pass.
    await expect(page.getByTestId("currency-state")).toContainText(/current/i);
    await expect(page.getByTestId("tests-table").locator("tr", { hasText: "PA-03" })).toContainText("pass");
    await expect(page.getByTestId("tests-table").locator("tr", { hasText: "PA-05" })).toContainText("fail");
    await expect(page.getByTestId("findings-table")).toContainText("PA-05");
    await expect(page.getByTestId("findings-table")).not.toContainText("PA-03");
    // The original run: history, side by side. Let the client navigation settle before navigating again.
    await page.waitForLoadState("networkidle");
    await page.goto(`/assurance/runs/${parRun}`);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("reviews-table")).toContainText(/qualify/i);
    const diff = page.getByTestId("reassessment-diff");
    await expect(diff.getByTestId("diff-verdict-from")).toContainText("Not supported");
    await expect(diff.getByTestId("diff-verdict-to")).toContainText("Not supported");
    await expect(diff.getByTestId("diff-verdict-changed")).toHaveText("unchanged");
    await expect(diff.getByTestId("diff-findings-removed")).toContainText("PA-03");
    await expect(diff.getByTestId("diff-findings-removed")).toContainText("critical");
    await expect(diff.getByTestId("diff-findings-added")).toContainText("PA-05");
    await expect(diff.getByTestId("diff-tests")).toContainText(/PA-03.*fail.*pass/);
    await expect(diff.getByTestId("diff-tests")).toContainText(/PA-05.*pass.*fail/);
    await expect(diff.getByTestId("diff-evidence")).toContainText(/idp-export-PAR-2026-Q4 v1.*idp-export-PAR-2026-Q4 v2/);
    await expect(diff).toContainText("The original run, its findings, its human decision and its signature are unchanged");
    // The raw record is still there, behind a disclosure.
    await expect(page.getByTestId("diff-raw")).toBeHidden();
    await diff.getByText("Raw comparison record (JSON)").click();
    await expect(page.getByTestId("diff-raw")).toContainText('"resultHashChanged": true');
  });

  test("9 and 10: the signature is still valid, and the original replays to the same result", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    await persona(page, "approver", "Hannah Brooks");
    await page.goto(`/assurance/runs/${parRun}`);
    const reviews = page.getByTestId("reviews-table");
    await reviews.getByRole("button", { name: /verify/i }).click();
    await expect(reviews).toContainText(/Signature valid/i);
    await page.getByTestId("replay-run").click();
    await expect(page.getByTestId("replays-table")).toContainText(/equivalent/i);
    await expect(page.getByTestId("replays-table")).toContainText(/pinned inputs/i);
  });
});
