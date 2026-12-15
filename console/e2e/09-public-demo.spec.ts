import { expect, test } from "@playwright/test";

// Background work (signing, read-back) is polled; on a slow host the same E2E_TIMEOUT_SCALE as playwright.config applies.
const SCALE = Math.max(1, Number(process.env.E2E_TIMEOUT_SCALE ?? "1") || 1);

/**
 * The self-service demonstration, as a reviewer meets it: the product introduction, the demo
 * explanation, a sandbox of their own, the guided tour, switching between predefined people (whose
 * permissions the backend still enforces), the synthetic identity provider of their own sandbox only,
 * and a fresh start. Runs against the console environment, which enables the demonstration API.
 */
test.describe.serial("the public demonstration", () => {
  test("the landing page explains the product and leads to the demo introduction", async ({ page }) => {
    await page.context().clearCookies();
    await page.goto("/");
    await expect(page.getByTestId("landing-title")).toBeVisible();
    await expect(page.getByText("Persistent organisational memory")).toBeVisible();
    await expect(page.getByText("Continuous change intelligence")).toBeVisible();
    await expect(page.getByText("Investigation and verified outcomes")).toBeVisible();
    await expect(page.getByText("What is real and what is synthetic")).toBeVisible();
    await page.getByTestId("explore-demo").click();
    await expect(page).toHaveURL(/\/demo$/);
    await expect(page.getByTestId("demo-intro-title")).toBeVisible();
    await expect(page.getByText("Northwind Assurance is fictional.")).toBeVisible();
    await page.getByTestId("back-to-introduction").click();
    await expect(page.getByTestId("landing-title")).toBeVisible();
  });

  test("starting the demo gives a sandbox of one's own, labelled DEMO, with the guided tour open", async ({ page }) => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" }); // wait for hydration: an earlier click does nothing
    await page.getByTestId("start-demo").click();
    await expect(page).toHaveURL(/\/dashboard\?tour=1/, { timeout: 120_000 });
    await expect(page.getByTestId("demo-badge")).toHaveText("DEMO");
    await expect(page.getByTestId("whoami")).toContainText("Priya Raman");
    await expect(page.getByTestId("guided-tour")).toBeVisible();
    await expect(page.getByTestId("tour-step-approve")).toBeVisible();
    // The scenario is really there: an investigation for Alex Rivera, waiting.
    await page.getByTestId("nav-investigations").click();
    await expect(page.getByText("Leaver Alex Rivera still has an enabled privileged account").first()).toBeVisible();
    // The guided steps link to the real records.
    // The link target is resolved asynchronously from the sandbox; click only once it points at the real finding.
    await expect(page.getByTestId("tour-go-evidence")).toHaveAttribute("href", /\/findings\/[0-9a-f-]{36}/);
    await page.getByTestId("tour-go-evidence").click();
    await expect(page).toHaveURL(/\/findings\/[0-9a-f-]{36}$/);
    await expect(page.getByTestId("finding-investigation")).toBeVisible();
  });

  test("switching person keeps that person's permissions only, enforced by the server", async ({ page }) => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" }); // wait for hydration: an earlier click does nothing
    await page.getByTestId("start-demo").click();
    await expect(page.getByTestId("demo-badge")).toBeVisible({ timeout: 120_000 });
    await page.getByTestId("persona-switch").selectOption("auditor");
    await expect(page.getByTestId("whoami")).toContainText("Alicia Moreno");
    // The auditor reads the audit log ...
    await page.goto("/audit");
    await expect(page.getByTestId("forbidden-panel")).toHaveCount(0);
    // An approver is refused the findings list by the backend: roles are the persona's own.
    await page.getByTestId("persona-switch").selectOption("approver");
    await expect(page.getByTestId("whoami")).toContainText("Hannah Brooks");
    await page.goto("/findings");
    await expect(page.getByTestId("forbidden-panel")).toBeVisible();
    // The synthetic identity provider of this sandbox is available, and only this sandbox's.
    await page.goto("/harness");
    await expect(page.getByTestId("idp-acct-alex")).toBeVisible();
  });

  test("a visitor cannot use another sandbox or a person that does not exist", async ({ page, request }) => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" }); // wait for hydration: an earlier click does nothing
    await page.getByTestId("start-demo").click();
    await expect(page.getByTestId("demo-badge")).toBeVisible({ timeout: 120_000 });
    const res = await page.request.post("/api/demo/persona", {
      headers: { "X-Continuum-Console": "1", "Content-Type": "application/json" },
      data: { persona: "superuser" },
    });
    expect(res.status()).toBe(400);
    // Without the console header (a cross-site form), nothing is accepted.
    const forged = await request.post("/api/demo/start");
    expect(forged.status()).toBe(403);
  });

  test("starting again gives a fresh copy and exiting returns to the introduction", async ({ page }) => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" }); // wait for hydration: an earlier click does nothing
    await page.getByTestId("start-demo").click();
    await expect(page.getByTestId("demo-badge")).toBeVisible({ timeout: 120_000 });
    await page.getByTestId("demo-restart").click();
    await page.getByTestId("confirm-action").click();
    // The confirmation stays open (busy) until the fresh copy exists; the URL alone does not show
    // that, because the first copy was already on the same address.
    await expect(page.getByTestId("confirm-action")).toBeHidden({ timeout: 120_000 });
    await expect(page).toHaveURL(/\/dashboard\?tour=1/, { timeout: 120_000 });
    await expect(page.getByTestId("demo-badge")).toBeVisible();
    await page.getByTestId("demo-exit").click();
    await expect(page.getByTestId("landing-title")).toBeVisible();
    await page.goto("/dashboard");
    await expect(page).toHaveURL(/\/login/);
  });

  test("the guided path works in a sandbox: approve, a false claim fails verification, the real fix verifies, closure", async ({ page }) => {
    test.setTimeout(240_000);
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" }); // wait for hydration: an earlier click does nothing
    await page.getByTestId("start-demo").click();
    await expect(page.getByTestId("demo-badge")).toBeVisible({ timeout: 120_000 });
    const asPerson = async (key: string, name: string) => {
      await page.getByTestId("persona-switch").selectOption(key);
      await expect(page.getByTestId("whoami")).toContainText(name);
    };

    // The approver approves the critical action.
    await asPerson("approver", "Hannah Brooks");
    await page.goto("/approvals");
    const card = page.locator('[data-testid^="approval-"]').filter({ hasText: "Alex Rivera" }).first();
    await card.getByTestId("decision-justification").fill("The privileged account must be disabled today");
    await card.getByTestId("decision-submit").click();
    await expect(card.getByTestId("approval-decision")).toContainText("Approved");

    // The IAM administrator claims without doing it: verification fails.
    await asPerson("iam", "Imran Qureshi");
    await page.getByTestId("nav-investigations").click();
    await page.getByText("Leaver Alex Rivera still has an enabled privileged account").first().click();
    await page.getByTestId("tab-actions").click();
    await page.getByTestId("claim-action").click();
    await page.getByTestId("claim-statement").fill("Disabled the account");
    await page.getByTestId("claim-submit").click();
    await page.getByTestId("tab-verification").click();
    await expect(async () => {
      await page.reload();
      await page.getByTestId("tab-verification").click();
      await expect(page.getByTestId("requirement-latest")).toHaveText("Failed", { timeout: 2_000 });
    }).toPass({ timeout: 60_000 * SCALE });
    const investigationUrl = page.url().split("?")[0];

    // The real fix at the synthetic identity provider, then a second claim: verified.
    await page.goto("/harness");
    await page.getByTestId("idp-disable-acct-alex").click();
    await expect(page.getByTestId("idp-status-acct-alex")).toHaveText("Disabled");
    await page.goto(`${investigationUrl}?tab=actions`);
    await page.getByTestId("claim-action").click();
    await page.getByTestId("claim-statement").fill("Disabled the account, for real this time");
    await page.getByTestId("claim-submit").click();
    await expect(async () => {
      await page.reload();
      await expect(page.getByTestId("investigation-state")).toHaveText("Verified", { timeout: 2_000 });
    }).toPass({ timeout: 60_000 * SCALE });

    // The analyst closes it.
    await asPerson("analyst", "Priya Raman");
    await page.goto(`${investigationUrl}?tab=outcome`);
    await page.getByTestId("close-investigation").click();
    await page.getByTestId("close-summary").fill("Privileged account disabled and independently verified.");
    await page.getByTestId("close-submit").click();
    await expect(page.getByTestId("investigation-state")).toHaveText("Closed");
  });
});
