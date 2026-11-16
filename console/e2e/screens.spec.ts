import { test } from "@playwright/test";
import fs from "node:fs";
import { backend, investigationIdByTitle, openInvestigation, signIn } from "./helpers";

// Not an assertion test: renders the main screens to test-results/screens so that the look can be
// reviewed. Skipped unless SCREENS=1.
test.skip(!process.env.SCREENS, "set SCREENS=1 to render screenshots");

test("render the main screens", async ({ page }) => {
  fs.mkdirSync("test-results/screens", { recursive: true });
  const shot = async (name: string) => {
    await page.waitForTimeout(1200);
    await page.screenshot({ path: `test-results/screens/${name}.png`, fullPage: true });
  };
  await page.goto("/login");
  await shot("00-login");
  await signIn(page, "analyst");
  await shot("01-dashboard-analyst");
  await page.goto("/findings");
  await shot("02-findings");
  await page.goto("/investigations");
  await shot("03-investigations");
  const dana = await investigationIdByTitle("analyst", "Dana");
  await openInvestigation(page, dana, "overview");
  await shot("04-detail-overview");
  for (const tab of ["actions", "verification", "outcome", "timeline"]) {
    await page.getByTestId(`tab-${tab}`).click();
    await shot(`05-dana-${tab}`);
  }
  const alex = await investigationIdByTitle("analyst", "Alex");
  await openInvestigation(page, alex, "approvals");
  await shot("06-alex-approvals");
  // Phase 5: the finding with its AI analysis, organisational memory, potentially outdated, AI settings
  const inv = (await backend<{ findingIds: string[] }>("analyst", "GET", `/api/v1/investigations/${alex}`)).body;
  await page.goto(`/findings/${inv.findingIds[0]}`);
  await page.waitForTimeout(2500);
  await shot("10-finding-ai-alex");
  const f = (await backend<{ summary: { rootEntityId: string } }>("analyst", "GET", `/api/v1/intelligence/findings/${inv.findingIds[0]}`)).body;
  await page.goto(`/memory/${f.summary.rootEntityId}`);
  await shot("11-memory-person");
  await page.goto("/outdated");
  await shot("12-outdated");
  await signIn(page, "admin");
  await page.goto("/ai-settings");
  await shot("13-ai-settings-admin");
  await signIn(page, "approver");
  await page.goto("/approvals");
  await shot("07-approvals-inbox-approver");
  await page.goto("/findings");
  await shot("08-findings-forbidden-approver");
  await signIn(page, "auditor");
  await page.goto("/audit");
  await shot("09-audit-auditor");
});
