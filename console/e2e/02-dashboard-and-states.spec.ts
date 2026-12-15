import { expect, test } from "@playwright/test";
import { signIn } from "./helpers";

// These run first, against the freshly seeded environment: one investigation closed (verified), one
// waiting for an approval, and three findings nobody has taken up. AP-3 adds one open investigation:
// the one opened from the leaver finding of the privileged access review (assurance-opened).

test("the dashboard shows the real state of the tenant", async ({ page }) => {
  await signIn(page, "analyst");
  await expect(page.getByTestId("tile-open")).toHaveText("2");
  await expect(page.getByTestId("tile-approvals")).toHaveText("1");
  await expect(page.getByTestId("tile-verification")).toHaveText("0");
  await expect(page.getByTestId("tile-findings")).toHaveText("3");
  await expect(page.getByTestId("dash-approvals")).toContainText("Alex Rivera");
  await expect(page.getByTestId("dash-by-state")).toContainText("Awaiting approval");
  await expect(page.getByTestId("dash-findings")).toContainText("Access not revoked");
});

test("a person who may not read findings sees that plainly, and the rest of the dashboard still works", async ({ page }) => {
  await signIn(page, "approver");
  await expect(page.getByTestId("tile-findings")).toHaveText("n/a");
  await expect(page.getByTestId("forbidden-panel")).toBeVisible();
  await expect(page.getByTestId("tile-approvals")).toHaveText("1");
});

test("the finding queue and the investigation list show real records", async ({ page }) => {
  await signIn(page, "analyst");
  await page.getByTestId("nav-findings").click();
  await expect(page.getByTestId("findings-table")).toContainText("Jordan Lee");
  await expect(page.getByTestId("findings-table")).toContainText("Alex Rivera");
  await page.getByTestId("nav-investigations").click();
  await expect(page.getByTestId("investigations-table")).toContainText("Dana Whitfield");
  await page.getByTestId("state-filter").selectOption("CLOSED");
  await expect(page.getByTestId("investigations-table")).toContainText("Dana Whitfield");
  await expect(page.getByTestId("investigations-table")).not.toContainText("Alex Rivera");
  await page.getByTestId("state-filter").selectOption("AWAITING_ACTION");
  await expect(page.getByTestId("empty-state")).toContainText("No investigations in this state");
});

test("a failed load is shown as unknown, never as zero or nothing waiting", async ({ page }) => {
  await page.route("**/api/backend/api/v1/investigations?limit=200", (route) =>
    route.fulfill({ status: 504, json: { status: 504, code: "BACKEND_TIMEOUT", detail: "The CONTINUUM API did not answer in time." } }),
  );
  await signIn(page, "analyst");
  for (const tile of ["tile-open", "tile-approvals", "tile-verification", "tile-findings", "tile-unverified-closures", "tile-overdue"]) {
    await expect(page.getByTestId(tile)).toHaveText("n/a");
  }
  await expect(page.getByText("No approvals are waiting")).toHaveCount(0);
  await expect(page.getByText("did not answer in time").first()).toBeVisible();
});

test("loading state: a slow answer shows progress, then the data", async ({ page }) => {
  await signIn(page, "analyst");
  await expect(page.getByTestId("tile-open")).toHaveText("2");
  await page.route("**/api/backend/api/v1/investigations?limit=200", async (route) => {
    await new Promise((r) => setTimeout(r, 1500));
    await route.continue();
  });
  await page.getByTestId("nav-investigations").click();
  await expect(page.getByTestId("loading").first()).toBeVisible();
  await expect(page.getByTestId("investigations-table")).toBeVisible();
  await expect(page.getByTestId("loading")).toHaveCount(0);
});

test("error state: when the console cannot reach its server the person is told and can retry", async ({ page }) => {
  await signIn(page, "analyst");
  await page.route("**/api/backend/api/v1/investigations?limit=200", (route) => route.abort());
  await page.getByTestId("nav-investigations").click();
  await expect(page.getByTestId("error-panel")).toContainText("could not reach");
  await page.unroute("**/api/backend/api/v1/investigations?limit=200");
  await page.getByRole("button", { name: "Try again" }).click();
  await expect(page.getByTestId("investigations-table")).toBeVisible();
});

test("error state: an unknown investigation is reported as not found, by the backend", async ({ page }) => {
  await signIn(page, "analyst");
  await page.goto("/investigations/00000000-0000-0000-0000-000000000000");
  await expect(page.getByTestId("error-panel")).toContainText("Not found");
});

test("empty states: a tenant with nothing shows empty lists, not errors", async ({ page }) => {
  await signIn(page, "other");
  await expect(page.getByTestId("tile-open")).toHaveText("0");
  await expect(page.getByTestId("tile-findings")).toHaveText("0");
  await page.getByTestId("nav-investigations").click();
  await page.waitForURL(/\/investigations$/);
  await expect(page.getByTestId("empty-state")).toContainText("no investigations yet");
  await page.getByTestId("nav-findings").click();
  await page.waitForURL(/\/findings$/);
  await expect(page.getByTestId("empty-state")).toContainText("no findings");
  await page.getByTestId("nav-approvals").click();
  await page.waitForURL(/\/approvals$/);
  await expect(page.getByTestId("empty-state").first()).toContainText("No approvals are waiting");
});
