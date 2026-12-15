import fs from "node:fs";
import { expect, test } from "@playwright/test";
import { backend, idFromUrl, investigation, localOf, openInvestigation, signIn } from "./helpers";

/**
 * The signature use case, driven through the console by the people who would do it, against the
 * real backend: a leaver's account is still enabled; the analyst investigates; the IAM administrator
 * claims to have disabled it (but has not, so independent verification fails); then really does it;
 * verification succeeds; only then can the investigation be closed as resolved. Every outcome below
 * was produced by the backend (rules, outbox, connector read-back), none is simulated here.
 */
test.describe.serial("the signature scenario, through the console", () => {
  let id = "";
  let accountId = "";
  const SHA = "3f".repeat(32);

  test("the analyst takes up the finding, owns it and plans the remediation and its verification", async ({ page }) => {
    await signIn(page, "analyst");
    await page.getByTestId("nav-findings").click();
    const row = page.locator('tr[data-testid^="finding-row-"]').filter({ hasText: "Jordan Lee" });
    await expect(row).toBeVisible();
    await row.getByRole("button", { name: "Open investigation" }).click();
    await expect(page.getByTestId("investigation-title")).toBeVisible();
    id = idFromUrl(page);
    await expect(page.getByTestId("investigation-state")).toHaveText("Open");
    await expect(page.getByTestId("tab-overview")).toBeVisible();
    await expect(page.getByTestId("overview-owner")).toContainText("Priya Raman");

    await page.getByTestId("start-investigation").click();
    await expect(page.getByTestId("investigation-state")).toHaveText("Investigating");

    await page.getByTestId("edit-details").click();
    await page.getByTestId("details-hypothesis").fill("The HR leaver notice did not reach the identity team.");
    await page.getByTestId("details-submit").click();
    await expect(page.getByTestId("overview-hypothesis")).toContainText("leaver notice");

    await page.getByTestId("tab-actions").click();
    await page.getByTestId("request-action").click();
    await page.getByTestId("action-description").fill("Disable the identity-provider account of Jordan Lee");
    await page.getByTestId("action-assignee").selectOption({ label: "Imran Qureshi" });
    await page.getByTestId("action-criteria").fill("The identity provider reports the account as disabled");
    await page.getByTestId("action-submit").click();
    await expect(page.getByTestId("action-state")).toHaveText("Requested");

    await page.getByTestId("tab-verification").click();
    await page.getByTestId("define-requirement").click();
    await expect(page.getByTestId("req-entity")).toContainText("jlee");
    await page.getByTestId("req-source-ref").fill("acct-jordan");
    await page.getByTestId("req-submit").click();
    await expect(page.getByTestId("requirement-latest")).toHaveText("Not yet verified");

    const inv = await investigation("analyst", id);
    accountId = (inv.requirements[0] as unknown as { predicate: { entityId: string } }).predicate.entityId;
    expect(inv.state).toBe("AWAITING_ACTION");
  });

  test("the IAM administrator claims the work is done, citing evidence; the claim changes nothing in memory", async ({ page }) => {
    await signIn(page, "iam");
    await openInvestigation(page, id, "actions");
    await page.getByTestId("claim-action").click();
    await page.getByTestId("claim-statement").fill("Disabled the account in the administration console");
    await page.getByTestId("evidence-add").click();
    await page.getByTestId("evidence-type").selectOption("SCREENSHOT");
    await page.getByTestId("evidence-title").fill("Admin console screenshot");
    await page.getByTestId("evidence-reference").fill("TICKET-1042");
    await page.getByTestId("evidence-sha").fill(SHA);
    await page.getByTestId("evidence-save").click();
    await expect(page.getByTestId("evidence-picker")).toContainText("Admin console screenshot");
    await page.getByTestId("claim-submit").click();
    await expect(page.getByTestId("action-state")).toHaveText("Completed claimed");
    await expect(page.getByTestId("claims")).toContainText("asserted, not verified");

    // the claim is an assertion: memory still says the account is enabled
    const facts = await backend<{ entries: { predicate: string; effective: { valueJson: string } }[] }>("analyst", "GET", `/api/v1/memory/entities/${accountId}/facts`);
    expect(facts.body.entries.find((e) => e.predicate === "enabled")?.effective.valueJson).toBe("true");
  });

  test("independent verification reads the provider back, finds the account still enabled, fails, and tells the administrator", async ({ page }) => {
    await expect
      .poll(async () => (await investigation("analyst", id)).requirements[0].latestResult, { timeout: 30_000 })
      .toBe("FAILED");

    await signIn(page, "iam");
    // two notices: the one from the seeded earlier investigation and this one
    await expect(page.getByTestId("notifications-count")).toHaveText("2");
    await page.getByTestId("notifications-button").click();
    await expect(page.getByTestId("notifications-panel")).toContainText("Action reopened");
    await expect(page.getByTestId("notifications-panel").locator(`a[href="/investigations/${id}"]`)).toHaveCount(1);

    await openInvestigation(page, id, "verification");
    await expect(page.getByTestId("requirement-latest")).toHaveText("Failed");
    await expect(page.getByTestId("attempt-row")).toHaveCount(1);
    await expect(page.getByTestId("attempt-row")).toContainText("enabled = true (expected false)");
    await expect(page.getByTestId("retry-status")).toContainText("action was reopened");
    await page.getByTestId("tab-actions").click();
    await expect(page.getByTestId("action-state")).toHaveText("Requested"); // the failed claim put the action back to work
  });

  test("closing as resolved before verification is refused by the system, visibly, and the refusal is audited", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, id, "outcome");
    await expect(page.getByTestId("verification-gate")).toContainText("0 of 1");
    await page.getByTestId("close-investigation").click();
    await page.getByTestId("close-summary").fill("Closing early");
    await page.getByTestId("close-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("CLOSURE_REQUIRES_VERIFIED_STATE");
    await expect(page.getByTestId("toast-error")).toBeVisible();
    await page.getByRole("button", { name: "Cancel" }).click();
    expect((await investigation("analyst", id)).state).toBe("AWAITING_ACTION");

    const audit = await backend<{ outcome: string; details: string }[]>("auditor", "GET", "/api/v1/audit/records?limit=1000");
    expect(audit.body.some((r) => r.outcome === "REJECTED" && r.details?.includes(id))).toBe(true);
  });

  test("the administrator really disables the account at the provider and claims again; verification now succeeds", async ({ page }) => {
    await signIn(page, "iam");
    await page.getByTestId("nav-harness").click();
    await expect(page.getByTestId("idp-status-acct-jordan")).toHaveText("Enabled");
    await page.getByTestId("idp-disable-acct-jordan").click();
    await expect(page.getByTestId("idp-status-acct-jordan")).toHaveText("Disabled");

    await openInvestigation(page, id, "actions");
    await page.getByTestId("claim-action").click();
    await page.getByTestId("claim-statement").fill("Disabled the account (second attempt)");
    await page.getByTestId("claim-submit").click();
    await expect(page.getByTestId("action-state")).toHaveText("Completed claimed");

    await expect.poll(async () => (await investigation("analyst", id)).state, { timeout: 30_000 }).toBe("VERIFIED");
  });

  test("the record shows both attempts and memory now holds the observed fact written by the read-back", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, id, "verification");
    await expect(page.getByTestId("investigation-state")).toHaveText("Verified");
    await expect(page.getByTestId("requirement-latest")).toHaveText("Verified");
    const rows = page.getByTestId("attempt-row");
    await expect(rows).toHaveCount(2);
    await expect(rows.nth(0)).toContainText("Failed");
    await expect(rows.nth(1)).toContainText("Verified");
    await expect(rows.nth(1)).toContainText("enabled = false (expected false)");
    await expect(rows.nth(1)).toContainText("Recorded in memory as observed fact");

    const facts = await backend<{ entries: { predicate: string; effective: { valueJson: string; basis: string } }[] }>("analyst", "GET", `/api/v1/memory/entities/${accountId}/facts`);
    const enabled = facts.body.entries.find((e) => e.predicate === "enabled")!.effective;
    expect(enabled.valueJson).toBe("false");
    expect(enabled.basis).toBe("OBSERVED");
  });

  test("the analyst closes the investigation as resolved", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, id, "outcome");
    await expect(page.getByTestId("verification-gate")).toContainText("1 of 1");
    await page.getByTestId("close-investigation").click();
    await expect(page.getByTestId("close-kind")).toHaveValue("RESOLVED_VERIFIED");
    await page.getByTestId("close-summary").fill("Account disabled and verified by read-back.");
    await page.getByTestId("close-submit").click();
    await expect(page.getByTestId("investigation-state")).toHaveText("Closed");
    await expect(page.getByTestId("outcome-kind")).toHaveText("Resolved verified");
    await expect(page.getByTestId("outcome-row")).toHaveCount(1);
  });

  test("point in time: the investigation can be viewed as it was between the failure and the second claim", async ({ page }) => {
    const timeline = (await backend<{ kind: string; at: string }[]>("analyst", "GET", `/api/v1/investigations/${id}/timeline`)).body;
    const failedAt = new Date(timeline.find((e) => e.kind === "VERIFICATION_FAILED")!.at).getTime();
    const claims = timeline.filter((e) => e.kind === "ACTION_CLAIMED");
    const secondClaimAt = new Date(claims[1].at).getTime();
    expect(secondClaimAt - failedAt, "the interactive steps between the failure and the second claim take seconds").toBeGreaterThan(3000);
    const moment = new Date(secondClaimAt - 1000).toISOString();

    await signIn(page, "analyst");
    await openInvestigation(page, id, "verification");
    await page.getByTestId("asof-input").fill(await localOf(page, moment));
    await page.getByTestId("asof-apply").click();
    await expect(page.getByTestId("asof-banner")).toBeVisible();
    await expect(page.getByTestId("investigation-state")).toHaveText("Awaiting action");
    await expect(page.getByTestId("attempt-row")).toHaveCount(1);
    await expect(page.getByTestId("attempt-row")).toContainText("Failed");
    await expect(page.getByTestId("tab-timeline")).toContainText("1");
    await page.getByTestId("tab-outcome").click();
    await expect(page.getByTestId("empty-state").first()).toBeVisible();
    await expect(page.getByTestId("close-investigation")).toHaveCount(0);

    await page.getByTestId("asof-clear").click();
    await expect(page.getByTestId("asof-banner")).toHaveCount(0);
    await expect(page.getByTestId("investigation-state")).toHaveText("Closed");
  });

  test("the auditor sees the claims and evidence, the refusal in the audit chain, an intact chain and an export with every evidence hash", async ({ page }) => {
    await signIn(page, "auditor");
    await openInvestigation(page, id, "actions");
    // claim statements and the evidence they cite are readable from the evidentiary record
    await page.getByTestId("load-statements").click();
    await expect(page.getByTestId("claims")).toContainText("Disabled the account in the administration console");
    await page.getByTestId("evidence-chip").first().click();
    await expect(page.getByTestId("evidence-detail")).toContainText("Admin console screenshot");
    await expect(page.getByTestId("evidence-detail")).toContainText(SHA);
    await page.keyboard.press("Escape");

    await page.getByTestId("tab-audit").click();
    await expect(page.getByTestId("audit-row").filter({ hasText: "REJECTED" })).not.toHaveCount(0);

    const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("export").click()]);
    const file = await download.path();
    const doc = JSON.parse(fs.readFileSync(file, "utf8")) as {
      contentHash: string;
      record: { investigation: { state: string; outcome: string }; evidence: { contentHash: string }[]; actions: { claims: { statement: string }[] }[] };
    };
    expect(doc.contentHash).toMatch(/^[0-9a-f]{64}$/);
    expect(doc.record.investigation.state).toBe("CLOSED");
    expect(doc.record.investigation.outcome).toBe("RESOLVED_VERIFIED");
    expect(doc.record.evidence.map((e) => e.contentHash)).toContain(SHA);
    expect(doc.record.actions[0].claims).toHaveLength(2);
    await expect(page.getByTestId("export-result")).toContainText("1 evidence reference");

    await page.getByTestId("nav-audit").click();
    await page.getByTestId("verify-chain").click();
    await expect(page.getByTestId("chain-result")).toContainText("The chain is intact");
  });

  test("if the account is enabled again later, the condition recurs as a new finding linked to the earlier one", async ({ page }) => {
    const earlier = (await backend<{ findingIds: string[] }>("analyst", "GET", `/api/v1/investigations/${id}`)).body.findingIds;
    // The IAM administrator re-enables the account at the provider, which reports it to CONTINUUM.
    await signIn(page, "iam");
    await page.goto("/harness");
    await page.getByTestId("idp-enable-acct-jordan").click();
    await expect(page.getByTestId("idp-status-acct-jordan")).toHaveText("Enabled");

    // The rule engine records a new episode linked to its predecessor. The earlier closure said the condition was gone
    // and the new episode contradicts it (FR-I-10, owner decision "reopen by rule"): the investigation is reopened by
    // the system, the new episode is linked to it, and the closure stays in the record.
    type F = { findingId: string; predecessorId?: string; episode: number; assessment: string };
    let recurrence: F | undefined;
    await expect
      .poll(
        async () => {
          const all = (await backend<F[]>("analyst", "GET", "/api/v1/intelligence/findings?limit=200")).body;
          recurrence = all.find((f) => f.predecessorId && earlier.includes(f.predecessorId));
          return recurrence?.episode ?? 0;
        },
        { timeout: 60_000 },
      )
      .toBeGreaterThan(1);
    expect(recurrence!.assessment).toBe("OPEN_ASSESSED");
    await expect.poll(async () => (await investigation("analyst", id)).state, { timeout: 60_000, intervals: [1000] }).toBe("OPEN");
    const reopened = await investigation("analyst", id);
    expect(reopened.outcome ?? null).toBeNull();
    expect(reopened.outcomes.map((o) => o.kind)).toEqual(["RESOLVED_VERIFIED"]);
    expect((await backend<{ findingIds: string[] }>("analyst", "GET", `/api/v1/investigations/${id}`)).body.findingIds).toContain(recurrence!.findingId);
    const timeline = (await backend<{ kind: string; payload: { rule?: string; findingId?: string } }[]>("analyst", "GET", `/api/v1/investigations/${id}/timeline`)).body;
    const rule = timeline.filter((e) => e.kind === "REOPENED_BY_RULE");
    expect(rule).toHaveLength(1);
    expect(rule[0].payload.rule).toBe("CONTRADICTING_EVENT");
    expect(rule[0].payload.findingId).toBe(recurrence!.findingId);

    await signIn(page, "analyst");
    await page.goto(`/findings/${recurrence!.findingId}`);
    await expect(page.getByTestId("finding-predecessor")).toBeVisible();
    await page.getByTestId("finding-predecessor").click();
    await expect(page).toHaveURL(new RegExp(`/findings/${recurrence!.predecessorId}$`));
  });
});
