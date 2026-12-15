import { expect, test, type Page } from "@playwright/test";

/**
 * Final completion features, in one real demonstration sandbox (synthetic data only):
 *  FR-A-04 dashboard tiles (unverified closures, overdue actions, outdated conclusions, connector health)
 *  FR-I-14 investigation templates (define, apply: ordinary actions and requirements, nothing verified)
 *  FR-M-12 file import of obligations, policies, controls and risks (check, import, re-import unchanged)
 *  FR-M-11 the imported file is retained: shown as kept, downloaded byte for byte after re-verification
 *  FR-I-15 PDF export of the evidentiary record (auditor; carries the record hash)
 * Expected values are read through the console's own proxy with the signed-in person's session, never mocked.
 */

test.use({ viewport: { width: 1440, height: 900 } });

type Inv = { investigationId: string; title: string; state: string; outcome?: string; actions: { description: string; state: string }[]; requirements: { method: string; latestResult?: string }[] };

async function persona(page: Page, key: string, who: string) {
  await page.getByTestId("persona-switch").selectOption(key);
  await expect(page.getByTestId("whoami")).toContainText(who);
}

async function read<T>(page: Page, apiPath: string): Promise<{ status: number; body: T }> {
  const r = await page.request.get(`/api/backend/api/v1${apiPath}`);
  return { status: r.status(), body: (r.status() === 200 ? await r.json() : undefined) as T };
}

const CSV = `ref,type,identifier,title,description,satisfies,implements,mitigates
OBL-1,OBLIGATION,ISO27001-A.5.18,,,,,
POL-1,POLICY,,Access control policy,,OBL-1,,
CTL-1,CONTROL,AC-02,,Leavers' accounts are disabled within one day,,POL-1,RSK-1
RSK-1,RISK,,Unauthorised access by former staff,,,,
`;

test.describe.serial("final completion features in a real sandbox", () => {
  let page: Page;
  test.beforeAll(async ({ browser }) => {
    page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  });
  test.afterAll(async () => {
    await page.context().close();
  });

  test("FR-A-04: the second dashboard row shows what the backend holds, and says when a role cannot see it", async () => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" });
    await page.getByTestId("start-demo").click();
    await expect(page).toHaveURL(/\/dashboard/, { timeout: 120_000 });
    await persona(page, "analyst", "Priya Raman");
    await page.goto("/dashboard");

    const invs = await read<Inv[]>(page, "/investigations?limit=200");
    expect(invs.status).toBe(200);
    const unverified = invs.body.filter((i) => i.state === "CLOSED" && i.outcome && i.outcome !== "RESOLVED_VERIFIED").length;
    await expect(page.getByTestId("tile-unverified-closures")).toHaveText(String(unverified));
    await expect(page.getByTestId("tile-overdue")).toHaveText(/^\d+$/);

    const stale = await read<unknown[]>(page, "/memory/conclusions/stale?limit=200");
    await expect(page.getByTestId("tile-stale")).toHaveText(stale.status === 200 ? String(stale.body.length) : "n/a");

    // An analyst cannot read connector sources: the tile says so instead of a number.
    const analystSources = await read<unknown[]>(page, "/integration/sources");
    if (analystSources.status === 403) {
      await expect(page.getByTestId("tile-connectors")).toHaveText("n/a");
    }

    // The tenant administrator sees "active of registered" exactly as the backend counts it.
    await persona(page, "admin", "Tenant Administrator");
    await page.goto("/dashboard");
    const sources = await read<{ state: string }[]>(page, "/integration/sources");
    expect(sources.status).toBe(200);
    const active = sources.body.filter((s) => s.state === "ACTIVE").length;
    await expect(page.getByTestId("tile-connectors")).toHaveText(`${active} of ${sources.body.length}`);
  });

  test("FR-I-14: an analyst defines a template and applies it; it creates ordinary, unverified work", async () => {
    await persona(page, "analyst", "Priya Raman");
    await page.goto("/investigations");
    await page.getByTestId("templates-link").click();
    await expect(page).toHaveURL(/\/investigations\/templates$/);
    await page.getByTestId("define-template").click();
    await page.getByTestId("tpl-name").fill("Leaver access follow-up");
    await page.getByTestId("tpl-hypothesis").fill("The leaver process missed this account");
    await page.getByTestId("tpl-action-desc-0").fill("Confirm the access review owner was told");
    await page.getByTestId("tpl-action-criteria-0").fill("The owner confirms in writing");
    await page.getByTestId("tpl-action-impact-0").selectOption("MEDIUM");
    await page.getByTestId("tpl-action-verify-0").selectOption("attestation");
    await page.getByLabel("What the independent person confirms").fill("The owner was informed");
    await page.getByTestId("tpl-submit").click();
    await expect(page.getByTestId("templates")).toContainText("Leaver access follow-up");
    await expect(page.getByTestId("templates")).toContainText("v1");

    // Apply it to an investigation that is open for work (starting one if it has not been started).
    const invs = await read<Inv[]>(page, "/investigations?limit=200");
    const target = invs.body.find((i) => i.state === "INVESTIGATING" || i.state === "AWAITING_ACTION") ?? invs.body.find((i) => i.state === "OPEN");
    expect(target, "the sandbox has an investigation that is not closed").toBeTruthy();
    await page.goto(`/investigations/${target!.investigationId}?tab=actions`);
    if (target!.state === "OPEN") {
      await page.getByTestId("start-investigation").click();
      await expect(page.getByTestId("start-investigation")).toBeHidden();
    }
    const before = (await read<Inv>(page, `/investigations/${target!.investigationId}`)).body;
    await page.getByTestId("apply-template").click();
    await expect(page.getByTestId("template-preview")).toContainText("Confirm the access review owner was told");
    await page.getByTestId("template-assignee").selectOption({ index: 1 });
    await page.getByTestId("template-apply").click();
    await expect(page.getByTestId("template-apply")).toBeHidden();

    const after = (await read<Inv>(page, `/investigations/${target!.investigationId}`)).body;
    expect(after.actions.length).toBe(before.actions.length + 1);
    const added = after.actions.find((a) => a.description === "Confirm the access review owner was told");
    expect(added, "the template's action exists as an ordinary action").toBeTruthy();
    expect(added!.state).not.toBe("VERIFIED");
    const attestations = (i: Inv) => i.requirements.filter((r) => r.method === "INDEPENDENT_ATTESTATION").length;
    expect(after.requirements.length).toBe(before.requirements.length + 1);
    expect(attestations(after)).toBe(attestations(before) + 1);
    expect(after.state).not.toBe("CLOSED");
  });

  test("FR-M-12: a GRC file is checked without writing, imported as asserted facts, and a re-import changes nothing", async () => {
    await page.goto("/memory");
    const file = { name: "grc-register.csv", mimeType: "text/csv", buffer: Buffer.from(CSV, "utf8") };
    await page.getByTestId("grc-file").setInputFiles(file);
    await page.getByTestId("grc-check").click();
    await expect(page.getByTestId("grc-result")).toContainText("Checked, nothing written");
    await expect(page.getByTestId("grc-result")).toContainText("4 records · 4 new");
    await expect(page.getByTestId("grc-items")).toContainText("CTL-1");

    await page.getByTestId("grc-import").click();
    await expect(page.getByTestId("grc-result")).toContainText("Imported");
    await expect(page.getByTestId("grc-result")).toContainText(/4 records · 4 new · 0 already in memory · [1-9]\d* facts recorded · 0 unchanged/);

    // The same file again: the entities exist, and every fact is unchanged.
    await page.getByTestId("grc-file").setInputFiles(file);
    await page.getByTestId("grc-import").click();
    await expect(page.getByTestId("grc-result")).toContainText(/4 records · 0 new · 4 already in memory · 0 facts recorded · [1-9]\d* unchanged/);
  });

  test("FR-M-11: the imported file is kept by CONTINUUM and downloads byte for byte after re-verification", async () => {
    await page.goto("/evidence");
    const row = page.getByTestId("evidence-table").locator("tr", { hasText: "GRC import: grc-register.csv" });
    await expect(row).toHaveCount(1);
    await expect(row.getByTestId("evidence-kept")).toContainText("Kept by CONTINUUM");
    const sha = (await import("node:crypto")).createHash("sha256").update(Buffer.from(CSV, "utf8")).digest("hex");
    await expect(row).toContainText(sha.slice(0, 12));
    const download = page.waitForEvent("download");
    await row.getByTestId("evidence-download").click();
    const d = await download;
    const bytes = await (await import("node:fs/promises")).readFile((await d.path())!);
    expect(bytes.toString("utf8")).toBe(CSV);
    await expect(page.getByTestId("toast-success").last()).toContainText("re-verified");
  });

  test("FR-I-15: an auditor exports the record as a PDF that states the record's content hash", async () => {
    await persona(page, "auditor", "Alicia Moreno");
    const invs = await read<Inv[]>(page, "/investigations?limit=200");
    const closed = invs.body.find((i) => i.state === "CLOSED") ?? invs.body[0];
    await page.goto(`/investigations/${closed.investigationId}?tab=audit`);
    const download = page.waitForEvent("download");
    await page.getByTestId("export-pdf").click();
    const d = await download;
    expect(d.suggestedFilename()).toMatch(/\.pdf$/);
    const bytes = await (await import("node:fs/promises")).readFile((await d.path())!);
    expect(bytes.subarray(0, 5).toString("latin1")).toBe("%PDF-");
    // The result names the record's content hash (the same as the JSON export's) and the SHA-256 of
    // exactly the file that was downloaded.
    const json = await read<{ contentHash: string }>(page, `/investigations/${closed.investigationId}/export`);
    expect(json.status).toBe(200);
    await expect(page.getByTestId("export-pdf-result")).toContainText(json.body.contentHash);
    const sha = (await import("node:crypto")).createHash("sha256").update(bytes).digest("hex");
    await expect(page.getByTestId("export-pdf-result")).toContainText(sha);
  });
});
