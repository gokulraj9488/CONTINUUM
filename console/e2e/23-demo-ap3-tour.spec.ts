import { expect, test, type Page } from "@playwright/test";

/**
 * AP-3: the real demonstration sandbox and its guided tour, end to end. A visitor starts a sandbox
 * (seeded through the real assurance services with synthetic data), follows the tour's steps, and
 * every screen shows persisted application state: the recertification run, the investigation
 * opened from a finding, the AI explanation (advisory, cited, unable to change the run), the
 * controlled organisational change, the staleness it causes, a person-started reassessment, a
 * human decision and the replay. Synthetic data only.
 */

async function persona(page: Page, key: string, who: string) {
  await page.getByTestId("persona-switch").selectOption(key);
  await expect(page.getByTestId("whoami")).toContainText(who);
}

let parRun = "";
let uarRun = "";

test.describe.serial("the guided demonstration of AP-3, in a real sandbox", () => {
  // One browser session for the whole tour: the sandbox is the visitor's cookie.
  let page: Page;
  test.beforeAll(async ({ browser }) => {
    page = await (await browser.newContext()).newPage();
  });
  test.afterAll(async () => {
    await page.context().close();
  });

  test("the tour opens with its legend and the AP-3 steps, labelled synthetic", async () => {
    await page.context().clearCookies();
    // Wait for hydration: a click before it does nothing on a cold server.
    await page.goto("/demo", { waitUntil: "networkidle" });
    await page.getByTestId("start-demo").click();
    await expect(page).toHaveURL(/\/dashboard\?tour=1/, { timeout: 120_000 });
    await expect(page.getByTestId("guided-tour")).toBeVisible();
    await expect(page.getByTestId("tour-legend")).toContainText(/synthetic and fictional/i);
    await expect(page.getByTestId("tour-legend")).toContainText(/verdict/i);
    for (const id of ["assure-claim", "uar-claim", "uar-tests", "investigate", "provenance", "explain-ai", "org-change", "stale", "reassess", "history"]) {
      await expect(page.getByTestId(`tour-step-${id}`)).toBeVisible();
    }
    await expect(page.getByTestId("demo-badge")).toHaveText("DEMO");
  });

  test("the recertification run is really there: AR tests, planted defects, verdict from the data", async () => {
    // The tour resolves the run ids asynchronously; click only once the link points at the run.
    await expect(page.getByTestId("tour-go-uar-tests")).toHaveAttribute("href", /\/assurance\/runs\/[0-9a-f-]{36}/);
    await page.getByTestId("tour-go-uar-tests").click();
    await expect(page).toHaveURL(/\/assurance\/runs\/[0-9a-f-]{36}/);
    uarRun = page.url().match(/runs\/([0-9a-f-]{36})/)![1];
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    for (const t of ["AR-03", "AR-04", "AR-05", "AR-06"]) {
      await expect(page.getByTestId("tests-table")).toContainText(t);
    }
    await expect(page.getByTestId("findings-table")).toContainText(/confirmed discrepancy|control failure|process deviation/i);
    await expect(page.getByTestId("currency-state")).toContainText(/current/i);
  });

  test("a finding is investigated: the investigation already exists and shows why and from where", async () => {
    await expect(page.getByTestId("tour-go-provenance")).toHaveAttribute("href", /\/assurance\/investigations\/[0-9a-f-]{36}/);
    await page.getByTestId("tour-go-provenance").click();
    await expect(page).toHaveURL(/\/assurance\/investigations\/[0-9a-f-]{36}/);
    await expect(page.getByTestId("narrative")).toBeVisible();
    await expect(page.getByTestId("linked-findings")).toContainText(/arivera|discrepancy/i);
    // The same finding opens the same investigation again, not a second one.
    await expect(page.getByTestId("tour-go-investigate")).toHaveAttribute("href", /\/assurance\/runs\/[0-9a-f-]{36}/);
    await page.getByTestId("tour-go-investigate").click();
    await expect(page).toHaveURL(/\/assurance\/runs\/[0-9a-f-]{36}/);
    parRun = page.url().match(/runs\/([0-9a-f-]{36})/)![1];
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("findings-table")).toContainText(/arivera/);
    await page.getByTestId("open-investigation-1").click();
    await expect(page).toHaveURL(/\/assurance\/investigations\/[0-9a-f-]{36}/);
  });

  test("the AI explains the result with cited facts, labelled, and the run does not change", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await page.getByTestId("request-explanation").click();
    const panel = page.getByTestId("assurance-explanation");
    await expect(panel.getByTestId("explain-facts")).toBeVisible({ timeout: 90_000 });
    await expect(page.getByText("AI-generated, explanatory only")).toBeVisible();
    // Facts cite items of this run; the interpretation is labelled as not verified.
    await expect(panel.locator("[data-kind='CLAIM']").first()).toBeVisible();
    await expect(panel.getByTestId("explain-facts").locator("[data-testid^='cite-T']").first()).toBeVisible();
    // The deterministic result is exactly as it was.
    await page.reload();
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("review-state")).toContainText(/not yet reviewed/i);
  });

  test("a different person records a signed human decision on the original run", async () => {
    await page.goto(`/assurance/runs/${uarRun}`);
    await persona(page, "approver", "Hannah Brooks");
    await page.goto(`/assurance/runs/${uarRun}`);
    await page.getByTestId("review-disposition").selectOption("REJECT");
    await page.getByTestId("review-reason").fill("A leaver's access was certified; the recertification is not accepted");
    await page.getByTestId("submit-review").click();
    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
  });

  test("a controlled organisational change makes both runs stale, with the reason", async () => {
    await page.goto("/harness");
    await persona(page, "analyst", "Priya Raman");
    await page.goto("/harness");
    await page.getByTestId("publish-org-change").click();
    // Navigating before the POST completes can cancel it on a slow host; wait for the confirmation first.
    await expect(page.getByText(/Revised HR export published/)).toBeVisible();
    await page.goto(`/assurance/runs/${uarRun}`);
    await expect(page.getByTestId("currency-state")).toContainText(/stale/i);
    await expect(page.getByTestId("stale-reasons")).toContainText(/snapshot/i);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
    await page.goto(`/assurance/runs/${parRun}`);
    await expect(page.getByTestId("currency-state")).toContainText(/stale/i);
  });

  test("a person starts the reassessment; the original, its decision and the history are preserved", async () => {
    await page.goto(`/assurance/runs/${uarRun}`);
    await page.getByTestId("reassess-reason").fill("HR reported a further leaver");
    await page.getByTestId("reassess-run").click();
    await expect(page).not.toHaveURL(new RegExp(uarRun));
    await expect(page.getByTestId("currency-state")).toContainText(/current/i);
    await page.goto(`/assurance/runs/${uarRun}`);
    await expect(page.getByTestId("reassessments-table")).toContainText("HR reported a further leaver");
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
  });

  test("the original run still replays to the same result from its pinned inputs", async () => {
    await page.goto(`/assurance/runs/${parRun}`);
    await page.getByTestId("replay-run").click();
    await expect(page.getByTestId("replays-table")).toContainText(/equivalent/i);
  });
});
