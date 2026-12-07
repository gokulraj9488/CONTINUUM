import { expect, test } from "@playwright/test";
import { backend, persona, signIn } from "./helpers";

/**
 * AP-3: user access recertification, investigation of a finding, change intelligence (staleness) and
 * human-started reassessment, driven through the real console against the real backend. Seed data is
 * synthetic and fictional. Expected results come from the seeded data, never from the product.
 */

const RUN = Date.now().toString(36);
const iso = (daysAgo: number) => new Date(Date.now() - daysAgo * 86_400_000).toISOString();
const day = (daysAgo: number) => iso(daysAgo).slice(0, 10);
const b64 = (s: string) => Buffer.from(s).toString("base64");
const ref = (s: string) => `ap3-${s}-${RUN}`;

const HR = "employee_id,employment_status,start_date,end_date,source_record_id\n";
const ID = "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n";
const DEC = "campaign_ref,provider,account_id,reviewer_ref,decision,decided_at,source_record_id\n";

async function post<T = Record<string, unknown>>(path: string, body: unknown) {
  const r = await backend<T>("analyst", "POST", path, body);
  expect(r.status, JSON.stringify(r.body)).toBeLessThan(300);
  return r.body;
}

async function snapshot(kind: string, logical: string, csv: string): Promise<string> {
  const r = await post<{ snapshotId: string }>("/api/v1/assurance/snapshots", {
    kind, logicalRef: logical, sourceSystem: `synthetic-${kind.toLowerCase()}`, asOf: iso(1), contentBase64: b64(csv),
  });
  return r.snapshotId;
}

const hrCsv = (leaverEnd: string) =>
  HR + `EMP-ANN-${RUN},ACTIVE,2019-01-01,,H1\nEMP-CAT-${RUN},TERMINATED,2018-01-01,${leaverEnd},H2\nEMP-MEL-${RUN},ACTIVE,2017-01-01,,H3\n`;
const idCsv = ID + `okta,acct-ann-${RUN},EMP-ANN-${RUN},ENABLED,false,User,I1\nokta,acct-cat-${RUN},EMP-CAT-${RUN},ENABLED,false,User,I2\n`;
// The reviewer certified a leaver's account: the planted defect.
const decCsv = DEC +
  `Q4-${RUN},okta,acct-ann-${RUN},EMP-MEL-${RUN},CERTIFY,${iso(15)},D1\n` +
  `Q4-${RUN},okta,acct-cat-${RUN},EMP-MEL-${RUN},CERTIFY,${iso(15)},D2\n`;

let runId = "";
let versionId = "";
let hrId = "";
let investigationId = "";

test.describe.serial("recertification, investigation, staleness and reassessment", () => {
  test("a recertification run finds the certified leaver and says why", async ({ page }) => {
    await post("/api/v1/assurance/evidence", {
      logicalRef: ref("signoff"), purpose: "ASSESSMENT_EVIDENCE", sourceSystem: "synthetic-grc", contentType: "text/plain",
      sensitivity: "MEDIUM", contentBase64: b64("SYNTHETIC: access recertification sign-off"),
    });
    hrId = await snapshot("HR", ref("hr"), hrCsv(day(40)));
    const idpId = await snapshot("IDENTITY", ref("idp"), idCsv);
    const decId = await snapshot("REVIEW_DECISION", ref("dec"), decCsv);
    const a = await post<{ versionId: string }>("/api/v1/assurance/assessments", {
      schemaVersion: "1", controlFamily: "USER_ACCESS_RECERTIFICATION", sourceSystem: "synthetic-grc", sourceRef: ref("uar"),
      controlRef: "AC-2", asOf: iso(0), conclusion: "PASSED", producedBy: { kind: "AI", name: "GRC Copilot (fictional AI tool)" },
      declaredAccountCount: 2,
      campaign: { ref: `Q4-${RUN}`, system: "okta", startDate: day(30), dueDate: day(10) },
      claims: [
        { key: "c1", type: "ALL_ACCOUNTS_REVIEWED", statement: "Every account was reviewed" },
        { key: "c2", type: "NO_LEAVER_CERTIFIED", statement: "No leaver was certified" },
      ],
      evidenceRefs: [ref("signoff")],
    });
    versionId = a.versionId;

    await signIn(page, "analyst");
    await page.getByTestId("nav-assurance").click();
    await page.getByTestId("open-run").click();
    await page.locator("#run-version").selectOption(versionId);
    await page.locator("#run-hr").selectOption(hrId);
    await page.locator("#run-id").selectOption(idpId);
    await expect(page.getByTestId("run-decisions")).toBeVisible();
    await page.getByTestId("run-decisions").selectOption(decId);
    await page.getByTestId("submit-run").click();
    await expect(page).toHaveURL(/\/assurance\/runs\/[0-9a-f-]{36}/);
    runId = page.url().match(/runs\/([0-9a-f-]{36})/)![1];

    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("findings-table")).toContainText(`acct-cat-${RUN}`);
    const api = await backend<{ run: { verdict: string; controlFamily?: string } }>("analyst", "GET", `/api/v1/assurance/runs/${runId}`);
    expect(api.body.run.verdict).toBe("UNSUPPORTED");
  });

  test("a different person's signed decision is recorded before anything changes", async ({ page }) => {
    await signIn(page, "approver");
    await page.goto(`/assurance/runs/${runId}`);
    await page.getByTestId("review-disposition").selectOption("REJECT");
    await page.getByTestId("review-reason").fill("Leaver account was certified; remediation required");
    await page.getByTestId("submit-review").click();
    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
  });

  test("the current run is shown as current, and a finding opens a persistent investigation", async ({ page }) => {
    await signIn(page, "analyst");
    await page.goto(`/assurance/runs/${runId}`);
    await expect(page.getByTestId("currency-state")).toContainText(/current/i);
    await page.getByTestId("open-investigation-1").click();
    await expect(page).toHaveURL(/\/assurance\/investigations\/[0-9a-f-]{36}/);
    investigationId = page.url().match(/investigations\/([0-9a-f-]{36})/)![1];
    await expect(page.getByTestId("linked-findings")).toContainText(`acct-cat-${RUN}`);
    await expect(page.getByTestId("narrative")).toBeVisible();
    // Opening it again returns the same investigation rather than a duplicate.
    await page.goto(`/assurance/runs/${runId}`);
    await page.getByTestId("open-investigation-1").click();
    await expect(page).toHaveURL(new RegExp(investigationId));
  });

  test("a newer snapshot makes the run stale with a stated reason; the verdict and decision stay put", async ({ page }) => {
    // The HR system is corrected: a new snapshot supersedes the one the run used.
    await snapshot("HR", ref("hr2"), hrCsv(day(39)));
    await signIn(page, "analyst");
    await page.goto(`/assurance/runs/${runId}`);
    await expect(page.getByTestId("currency-state")).toContainText(/stale/i);
    await expect(page.getByTestId("stale-reasons")).toContainText(/snapshot/i);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
    // The investigation shows the run as stale, and changes nothing. (Its conclusion is flagged as
    // possibly stale only once it has one: this investigation is still open.)
    await page.goto(`/assurance/investigations/${investigationId}`);
    await expect(page.getByTestId("investigation-runs")).toContainText(/stale/i);
    await expect(page.getByTestId("possibly-stale")).toHaveCount(0);
  });

  test("a person starts the reassessment; history is preserved and differences recorded", async ({ page }) => {
    await signIn(page, "analyst");
    await page.goto(`/assurance/runs/${runId}`);
    await page.getByTestId("reassess-reason").fill("HR corrected the leaver's end date");
    await page.getByTestId("reassess-run").click();
    await expect(page).not.toHaveURL(new RegExp(runId));
    await expect(page).toHaveURL(/\/assurance\/runs\/[0-9a-f-]{36}/);
    const newRun = page.url().match(/runs\/([0-9a-f-]{36})/)![1];
    expect(newRun).not.toBe(runId);

    // The original run, its verdict and the signed decision are untouched.
    const original = await backend<{ run: { verdict: string }; reviews: { disposition: string }[] }>("analyst", "GET", `/api/v1/assurance/runs/${runId}`);
    expect(original.body.run.verdict).toBe("UNSUPPORTED");
    expect(original.body.reviews[0].disposition).toBe("REJECT");
    const list = await backend<{ newRunId: string; reason: string }[]>("analyst", "GET", `/api/v1/assurance/runs/${runId}/reassessments`);
    expect(list.body.map((r) => r.newRunId)).toContain(newRun);

    await page.goto(`/assurance/runs/${runId}`);
    await expect(page.getByTestId("reassessments-table")).toContainText("HR corrected");
  });

  test("tenant restrictions: another tenant and a read-only role cannot see or reassess it", async () => {
    // A person of another tenant cannot see the run at all.
    const other = await backend("other", "GET", `/api/v1/assurance/runs/${runId}/staleness`);
    expect(other.status).toBe(404);
    const otherReassess = await backend("other", "POST", `/api/v1/assurance/runs/${runId}/reassess`, { reason: "cross-tenant attempt" });
    expect(otherReassess.status).toBe(404);
    // A role without the right to run assurance is refused, and nothing is created.
    const before = await backend<unknown[]>("analyst", "GET", `/api/v1/assurance/runs/${runId}/reassessments`);
    const refused = await backend("auditor", "POST", `/api/v1/assurance/runs/${runId}/reassess`, { reason: "should be refused" });
    expect([401, 403]).toContain(refused.status);
    const after = await backend<unknown[]>("analyst", "GET", `/api/v1/assurance/runs/${runId}/reassessments`);
    expect(after.body).toHaveLength(before.body.length);
  });

  test("the live sources screen states the source's status and never shows a secret", async ({ page }) => {
    await signIn(page, "admin");
    await page.goto("/assurance/sources");
    await expect(page.getByTestId("entra-status")).toBeVisible();
    await expect(page.getByTestId("fetch-log")).toBeVisible();
    // A sync that cannot run (not configured or not enabled here) is refused visibly, not silently.
    await page.getByTestId("sync-entra").click();
    await expect(page.getByTestId("form-error").or(page.getByTestId("last-failure")).first()).toBeVisible();
    await expect(page.locator("body")).not.toContainText(/client_secret|password/i);
  });
});
