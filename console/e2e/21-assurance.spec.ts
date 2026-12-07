import { expect, test, type Page } from "@playwright/test";
import { backend, persona, signIn } from "./helpers";

/**
 * AP-2: the privileged access review assurance workflow, driven through the real console against the
 * real backend (no mocks, no stubs): a person uploads evidence, imports HR and identity populations,
 * submits an assessment, runs the tests, reads the discrepancies and the verdict, and a different
 * person records a human decision that is visible, persisted and signed. Synthetic data only.
 * Expected results are computed from the data each scenario seeds, never hard-coded in the product.
 */

const RUN = Date.now().toString(36);
const day = (offset: number) => new Date(Date.now() - offset * 86_400_000).toISOString().slice(0, 10);

type Ids = { e1: string; e2: string; e3: string; a1: string; a2: string; a3: string };
const ids = (p: string): Ids => ({
  e1: `E-${p}-${RUN}-1`, e2: `E-${p}-${RUN}-2`, e3: `E-${p}-${RUN}-3`,
  a1: `root-${p}-${RUN}-1`, a2: `owner-${p}-${RUN}-2`, a3: `ops-${p}-${RUN}-3`,
});

const hrCsv = (i: Ids) =>
  "employee_id,employment_status,start_date,end_date,source_record_id\n" +
  `${i.e1},ACTIVE,2019-03-01,,HR-1\n${i.e2},ACTIVE,2021-06-15,,HR-2\n${i.e3},TERMINATED,2018-01-10,${day(40)},HR-3\n`;

const idCsv = (i: Ids, leaverEnabled: boolean) =>
  "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n" +
  `aws,${i.a1},${i.e1},ENABLED,true,Administrator,ID-1\n` +
  `gcp,${i.a2},${i.e2},ENABLED,true,Owner,ID-2\n` +
  `aws,${i.a3},${i.e3},${leaverEnabled ? "ENABLED" : "DISABLED"},true,PowerUser,ID-3\n`;

function assessment(p: string, i: Ids, includeLeaver: boolean) {
  const accounts = [
    { provider: "aws", accountId: i.a1, outcome: "RETAINED" },
    { provider: "gcp", accountId: i.a2, outcome: "RETAINED" },
    ...(includeLeaver ? [{ provider: "aws", accountId: i.a3, outcome: "RETAINED" }] : []),
  ];
  return JSON.stringify(
    {
      schemaVersion: "1",
      controlFamily: "PRIVILEGED_ACCESS_REVIEW",
      sourceSystem: "synthetic-grc",
      sourceRef: `ASM-${p}-${RUN}`,
      controlRef: "PAR-QUARTERLY",
      asOf: new Date(Date.now() - 86_400_000).toISOString(),
      conclusion: "PASSED",
      producedBy: { kind: "HUMAN", name: "IT Security" },
      declaredPrivilegedAccountCount: accounts.length,
      claims: [
        { key: "c1", type: "NO_TERMINATED_HOLDERS", statement: "No leaver holds privileged access" },
        { key: "c2", type: "POPULATION_COMPLETE", statement: "All privileged accounts were reviewed" },
        { key: "c3", type: "POPULATION_COUNT", statement: `${accounts.length} privileged accounts`, value: accounts.length },
      ],
      reviewedAccounts: accounts,
      evidenceRefs: [`signoff-${p}-${RUN}`],
    },
    null,
    2,
  );
}

async function dismiss(page: Page) {
  await page.keyboard.press("Escape");
}

/** Uploads the assessment's evidence file through the dialog. */
async function uploadEvidence(page: Page, ref: string) {
  await page.getByTestId("open-evidence").click();
  await page.locator("#ev-ref").fill(ref);
  await page.locator("#ev-src").fill("synthetic-grc");
  await page.locator("#ev-file").setInputFiles({ name: "signoff.txt", mimeType: "text/plain", buffer: Buffer.from(`Review sign-off ${ref}`) });
  await page.getByTestId("submit-evidence").click();
  await page.getByTestId("tab-evidence").click();
  await expect(page.getByTestId("evidence-table")).toContainText(ref);
}

async function importPopulation(page: Page, kind: "HR" | "IDENTITY", ref: string, csv: string, asOf: string) {
  await page.getByTestId("open-population").click();
  await page.locator("#pop-kind").selectOption(kind);
  await page.locator("#pop-asof").fill(asOf);
  await page.locator("#pop-ref").fill(ref);
  await page.locator("#pop-src").fill(kind === "HR" ? "synthetic-hris" : "synthetic-idp");
  await page.locator("#pop-file").setInputFiles({ name: `${ref}.csv`, mimeType: "text/csv", buffer: Buffer.from(csv) });
  await page.getByTestId("submit-population").click();
  await expect(page.getByTestId("import-result")).toContainText("rows accepted");
  await dismiss(page);
  await page.getByTestId("tab-populations").click();
  await expect(page.getByTestId("snapshots-table")).toContainText(kind === "HR" ? "HR" : "IDENTITY");
}

async function submitAssessment(page: Page, json: string, sourceRef: string) {
  await page.getByTestId("open-assessment").click();
  await page.getByTestId("assessment-json").fill(json);
  await page.getByTestId("submit-assessment").click();
  await page.getByTestId("tab-assessments").click();
  await expect(page.getByTestId("assessments-table")).toContainText(sourceRef);
}

async function ids2(sourceRef: string, hrRef: string, idRef: string) {
  const versions = (await backend<{ versionId: string; sourceRef: string }[]>("analyst", "GET", "/api/v1/assurance/assessments?limit=200")).body;
  const snaps = (await backend<{ snapshotId: string; evidenceId: string }[]>("analyst", "GET", "/api/v1/assurance/snapshots?limit=200")).body;
  const evidence = (await backend<{ evidenceId: string; logicalRef: string }[]>("analyst", "GET", "/api/v1/assurance/evidence?limit=200")).body;
  const refOf = new Map(evidence.map((e) => [e.evidenceId, e.logicalRef]));
  const snap = (ref: string) => snaps.find((s) => refOf.get(s.evidenceId) === ref)!.snapshotId;
  return { version: versions.find((v) => v.sourceRef === sourceRef)!.versionId, hr: snap(hrRef), id: snap(idRef) };
}

/** The full person-driven path, up to the run page. Returns the run id. */
async function runWorkflow(page: Page, p: string, opts: { leaverEnabled: boolean; includeLeaver: boolean; hrAsOf: string }) {
  const i = ids(p);
  const sourceRef = `ASM-${p}-${RUN}`;
  await signIn(page, "analyst");
  await page.getByTestId("nav-assurance").click();
  await expect(page).toHaveURL(/\/assurance$/);
  await uploadEvidence(page, `signoff-${p}-${RUN}`);
  await importPopulation(page, "HR", `hr-${p}-${RUN}`, hrCsv(i), opts.hrAsOf);
  await importPopulation(page, "IDENTITY", `idp-${p}-${RUN}`, idCsv(i, opts.leaverEnabled), day(1));
  await submitAssessment(page, assessment(p, i, opts.includeLeaver), sourceRef);
  await expect(page.getByTestId("asserted-badge").first()).toContainText("not verified");

  const pick = await ids2(sourceRef, `hr-${p}-${RUN}`, `idp-${p}-${RUN}`);
  await page.getByTestId("open-run").click();
  await page.locator("#run-version").selectOption(pick.version);
  await page.locator("#run-hr").selectOption(pick.hr);
  await page.locator("#run-id").selectOption(pick.id);
  await page.getByTestId("submit-run").click();
  await expect(page).toHaveURL(/\/assurance\/runs\/[0-9a-f-]{36}/);
  return page.url().match(/runs\/([0-9a-f-]{36})/)![1];
}

let defectRun = "";
const D = ids("def");

test.describe.serial("privileged access review assurance, through the console", () => {
  test("a seeded defect is found from the data, explained, and not presented as verified", async ({ page }) => {
    defectRun = await runWorkflow(page, "def", { leaverEnabled: true, includeLeaver: true, hrAsOf: day(1) });

    await expect(page.getByTestId("verdict")).toContainText("Not supported");
    await expect(page.getByTestId("review-state")).toContainText("Not yet reviewed");
    // The discrepancy: the leaver's privileged account, found by the independent reconciliation.
    await expect(page.getByTestId("findings-table")).toContainText(D.a3);
    await expect(page.getByTestId("findings-table")).toContainText(/confirmed discrepancy/i);
    await expect(page.getByTestId("verdict-reasons")).toBeVisible();
    await expect(page.getByTestId("reconciliation-table")).toContainText(D.a3);
    // The claim stays an assertion; the verdict is not a decision.
    await expect(page.getByTestId("claims-table")).toContainText(/asserted/i);

    // Facts checked directly against the API: the same verdict, computed by the backend.
    const run = await backend<{ run: { verdict: string }; findings: { subject: string }[] }>("analyst", "GET", `/api/v1/assurance/runs/${defectRun}`);
    expect(run.body.run.verdict).toBe("UNSUPPORTED");
    expect(JSON.stringify(run.body.findings)).toContain(D.a3);
  });

  test("a different person records a human decision that is visible, persisted and signed", async ({ page }) => {
    await signIn(page, "approver");
    await page.goto(`/assurance/runs/${defectRun}`);
    await expect(page.getByTestId("verdict")).toContainText("Not supported");

    await page.getByTestId("review-disposition").selectOption("REJECT");
    await page.getByTestId("review-reason").fill(`Leaver ${D.a3} still holds privileged access; remediation required`);
    await page.getByTestId("submit-review").click();

    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
    await expect(page.getByTestId("reviews-table")).toContainText(D.a3);
    await expect(page.getByTestId("review-state")).toContainText(/reject/i);
    // The machine verdict is untouched by the human decision.
    await expect(page.getByTestId("verdict")).toContainText("Not supported");

    // Persisted: a fresh load, and another person, see it.
    await page.reload();
    await expect(page.getByTestId("reviews-table")).toContainText(/reject/i);
    const stored = await backend<{ disposition: string; reviewedBy: string; reviewId: string; current: boolean }[]>("analyst", "GET", `/api/v1/assurance/runs/${defectRun}/reviews`);
    expect(stored.body).toHaveLength(1);
    expect(stored.body[0].disposition).toBe("REJECT");
    expect(stored.body[0].reviewedBy).toBe(persona("approver").actorId);
    expect(stored.body[0].current).toBe(true);

    // Signed and traceable: the decision record verifies (signing is asynchronous).
    await expect
      .poll(
        async () => (await backend<{ status: string }>("admin", "POST", "/api/v1/trust/verify", { recordType: "assurance.review", recordId: stored.body[0].reviewId })).body.status,
        { timeout: 60_000, intervals: [1000, 2000, 3000] },
      )
      .toBe("VALID");
  });

  test("the person who ran it cannot decide it, and the refusal is shown", async ({ page }) => {
    await signIn(page, "analyst");
    await page.goto(`/assurance/runs/${defectRun}`);
    await page.getByTestId("review-disposition").selectOption("ACCEPT");
    await page.getByTestId("submit-review").click();
    await expect(page.getByTestId("form-error")).toBeVisible();
    const after = await backend<unknown[]>("analyst", "GET", `/api/v1/assurance/runs/${defectRun}/reviews`);
    expect(after.body).toHaveLength(1);
  });

  test("replay reproduces the recorded result from the pinned inputs", async ({ page }) => {
    await signIn(page, "analyst");
    await page.goto(`/assurance/runs/${defectRun}`);
    await page.getByTestId("replay-run").click();
    await expect(page.getByTestId("replays-table")).toContainText(/equivalent/i);
  });

  test("a clean review is supported, and still only a claim until a person decides", async ({ page }) => {
    const i = ids("cln");
    const run = await runWorkflow(page, "cln", { leaverEnabled: false, includeLeaver: false, hrAsOf: day(1) });
    await expect(page.getByTestId("verdict")).toContainText("Supported");
    await expect(page.getByTestId("review-state")).toContainText("Not yet reviewed");
    await expect(page.getByTestId("findings-table")).toHaveCount(0);
    const r = await backend<{ run: { verdict: string }; findings: unknown[] }>("analyst", "GET", `/api/v1/assurance/runs/${run}`);
    expect(r.body.run.verdict).toBe("SUPPORTED");
    expect(r.body.findings).toHaveLength(0);
    expect(i.a1).toBeTruthy();
  });

  test("evidence that cannot be trusted (a stale HR population) is inconclusive, never supported", async ({ page }) => {
    const run = await runWorkflow(page, "stl", { leaverEnabled: false, includeLeaver: false, hrAsOf: day(90) });
    await expect(page.getByTestId("verdict")).toContainText("Inconclusive");
    const r = await backend<{ run: { verdict: string } }>("analyst", "GET", `/api/v1/assurance/runs/${run}`);
    expect(r.body.run.verdict).toBe("INCONCLUSIVE");
  });

  test("a person without the permission is refused, in the console and by the API", async ({ page }) => {
    await signIn(page, "auditor");
    await page.goto("/assurance");
    // May read; may not write.
    const submit = await page.request.post("/api/backend/api/v1/assurance/assessments", {
      data: JSON.parse(assessment("aud", ids("aud"), false)),
      headers: { "X-Continuum-Console": "1" },
    });
    expect(submit.status()).toBe(403);
    const evidence = await page.request.post("/api/backend/api/v1/assurance/evidence", {
      data: { logicalRef: "x", purpose: "ASSESSMENT_EVIDENCE", sourceSystem: "s", contentType: "text/plain", sensitivity: "LOW", contentBase64: "eA==" },
      headers: { "X-Continuum-Console": "1" },
    });
    expect(evidence.status()).toBe(403);
    const review = await page.request.post(`/api/backend/api/v1/assurance/runs/${defectRun}/reviews`, {
      data: { disposition: "ACCEPT" },
      headers: { "X-Continuum-Console": "1" },
    });
    expect(review.status()).toBe(403);
    // Erasure is not offered to the browser at all.
    const erase = await page.request.post("/api/backend/api/v1/assurance/subjects/erase", {
      data: { subjects: [D.a3], reason: "x" },
      headers: { "X-Continuum-Console": "1" },
    });
    expect([403, 404]).toContain(erase.status());
    const check = await backend<{ run: { reviewState: string } }>("analyst", "GET", `/api/v1/assurance/runs/${defectRun}`);
    expect(check.body.run.reviewState).toBe("REJECT");
  });

  test("another organisation cannot see or touch any of it", async ({ page }) => {
    await signIn(page, "other");
    await page.goto(`/assurance/runs/${defectRun}`);
    await expect(page.getByTestId("error-panel")).toContainText("Not found");
    await expect(page.getByTestId("verdict")).toHaveCount(0);

    for (const path of ["runs", "assessments", "snapshots", "evidence"]) {
      const r = await page.request.get(`/api/backend/api/v1/assurance/${path}?limit=200`);
      expect(r.status(), path).toBe(200);
      expect(JSON.stringify(await r.json()), path).not.toContain(RUN);
    }
    const attempt = await page.request.post(`/api/backend/api/v1/assurance/runs/${defectRun}/reviews`, {
      data: { disposition: "ACCEPT" },
      headers: { "X-Continuum-Console": "1" },
    });
    expect([403, 404]).toContain(attempt.status());
    const replay = await page.request.post(`/api/backend/api/v1/assurance/runs/${defectRun}/replay`, { data: {}, headers: { "X-Continuum-Console": "1" } });
    expect([403, 404]).toContain(replay.status());
    const mine = await backend<{ run: { reviewState: string } }>("analyst", "GET", `/api/v1/assurance/runs/${defectRun}`);
    expect(mine.body.run.reviewState).toBe("REJECT");
  });
});
