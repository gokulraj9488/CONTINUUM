import { expect, test } from "@playwright/test";
import { backend, investigation, investigationIdByTitle, signIn } from "./helpers";

// Another organisation's analyst, signed in through the console, must not be able to see or touch
// anything of the working tenant, by any route the console offers or the proxy would forward.

test("another tenant cannot open the working tenant's investigation, approval, finding or export", async ({ page }) => {
  const dana = await investigationIdByTitle("analyst", "Dana");
  const alex = await investigationIdByTitle("analyst", "Alex");
  const alexInv = await investigation("analyst", alex);
  const approvalId = alexInv.actions[0].approvalRequestId!;
  const finding = (await backend<{ findingId: string }[]>("analyst", "GET", "/api/v1/intelligence/findings")).body[0].findingId;

  await signIn(page, "other");

  await page.goto(`/investigations/${dana}`);
  await expect(page.getByTestId("error-panel")).toContainText("Not found");
  await expect(page.getByTestId("investigation-title")).toHaveCount(0);

  const get = (p: string) => page.request.get(`/api/backend/api/v1${p}`);
  expect((await get(`/investigations/${dana}`)).status()).toBe(404);
  expect((await get(`/investigations/${dana}/timeline`)).status()).toBe(404);
  expect((await get(`/investigations/approval-requests/${approvalId}`)).status()).toBe(404);
  expect((await get(`/intelligence/findings/${finding}`)).status()).toBe(404);
  expect([403, 404]).toContain((await get(`/investigations/${dana}/export`)).status());

  // a write is refused the same way, and nothing changes in the working tenant
  const before = await investigation("analyst", alex);
  const start = await page.request.post(`/api/backend/api/v1/investigations/${alex}/start`, { data: {}, headers: { "X-Continuum-Console": "1" } });
  expect([403, 404, 409]).toContain(start.status());
  const decide = await page.request.post(`/api/backend/api/v1/investigations/approval-requests/${approvalId}/decision`, {
    data: { decision: "APPROVED", justification: "x", packageHash: "0".repeat(64) },
    headers: { "X-Continuum-Console": "1" },
  });
  expect([403, 404]).toContain(decide.status());
  const after = await investigation("analyst", alex);
  expect(after.state).toBe(before.state);
  expect(after.actions[0].state).toBe(before.actions[0].state);
});

test("each tenant's lists contain only its own records", async ({ page }) => {
  await signIn(page, "other");
  const mine = await page.request.get("/api/backend/api/v1/investigations?limit=200");
  expect(await mine.json()).toEqual([]);
  const findings = await page.request.get("/api/backend/api/v1/intelligence/findings?limit=200");
  expect(await findings.json()).toEqual([]);

  await signIn(page, "analyst");
  const theirs = await page.request.get("/api/backend/api/v1/investigations?limit=200");
  const titles = ((await theirs.json()) as { title: string }[]).map((i) => i.title);
  expect(titles.length).toBeGreaterThan(0);
  expect(titles.some((t) => t.includes("Dana Whitfield"))).toBe(true);
});

test("a person without audit permission cannot read the audit history, whichever tenant", async ({ page }) => {
  await signIn(page, "other");
  await page.getByTestId("nav-audit").click();
  await expect(page.getByTestId("forbidden-panel")).toBeVisible();
});
