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

test("render the public introduction and the demonstration", async ({ page, browser }) => {
  test.setTimeout(240_000);
  fs.mkdirSync("test-results/screens", { recursive: true });
  const shot = async (name: string) => {
    await page.waitForTimeout(1200);
    // The guided tour is a fixed panel: render what the visitor sees in the window.
    await page.screenshot({ path: `test-results/screens/${name}.png`, fullPage: !name.startsWith("2") || name.startsWith("20") || name.startsWith("21") });
  };
  await page.context().clearCookies();
  await page.goto("/");
  await shot("20-landing");
  await page.goto("/demo");
  await shot("21-demo-introduction");
  await page.getByTestId("start-demo").click();
  await page.getByTestId("demo-badge").waitFor({ timeout: 120_000 });
  await shot("22-demo-dashboard-with-tour");
  await page.getByTestId("tour-go-evidence").click();
  await page.getByTestId("finding-investigation").waitFor();
  await page.waitForTimeout(2500);
  await shot("23-demo-finding-with-tour");
  await page.getByTestId("persona-switch").selectOption("approver");
  await page.getByTestId("whoami").getByText("Hannah Brooks").waitFor();
  await page.goto("/approvals");
  await shot("24-demo-approver-inbox");

  const phone = await browser.newPage({ viewport: { width: 390, height: 844 } });
  await phone.goto("/");
  await phone.waitForTimeout(1200);
  await phone.screenshot({ path: "test-results/screens/25-landing-phone.png", fullPage: true });
  await phone.goto("/demo");
  await phone.waitForTimeout(800);
  await phone.screenshot({ path: "test-results/screens/26-demo-introduction-phone.png", fullPage: true });
  await phone.close();
});

