import { expect, test } from "@playwright/test";
import { backend, deniedReasons, idFromUrl, investigation, localInSeconds, openInvestigation, signIn } from "./helpers";

/**
 * Separation of duty (SEC-50, SEC-51, SEC-52), tried by people whose roles ALLOW the action: the
 * rule, not the role, refuses them. Peter Nolan holds analyst, approver and risk acceptor; Olivia
 * Grant holds action owner and verifier. The system refuses each attempt and the console shows why.
 */
test.describe.serial("separation of duty", () => {
  let morgan = "";
  let sasha = "";
  let approvalId = "";

  async function takeUpFinding(page: import("@playwright/test").Page, who: string) {
    await page.getByTestId("nav-findings").click();
    const row = page.locator('tr[data-testid^="finding-row-"]').filter({ hasText: who });
    await expect(row).toBeVisible();
    await row.getByRole("button", { name: "Open investigation" }).click();
    await expect(page.getByTestId("investigation-title")).toBeVisible();
    const id = idFromUrl(page);
    await page.getByTestId("start-investigation").click();
    await expect(page.getByTestId("investigation-state")).toHaveText("Investigating");
    return id;
  }

  test("a requester who is also an approver cannot approve their own high-impact request", async ({ page }) => {
    await signIn(page, "lead");
    morgan = await takeUpFinding(page, "Morgan Ellis");

    await page.getByTestId("tab-actions").click();
    await page.getByTestId("request-action").click();
    await page.getByTestId("action-description").fill("Disable the identity-provider account of Morgan Ellis");
    await page.getByTestId("action-assignee").selectOption({ label: "Olivia Grant" });
    await page.getByTestId("action-criteria").fill("The identity provider reports the account as disabled");
    await page.getByTestId("action-impact").selectOption("HIGH");
    await page.getByTestId("action-submit").click();
    await expect(page.getByTestId("action-approval")).toContainText("waiting for an approver");
    approvalId = (await investigation("lead", morgan)).actions[0].approvalRequestId!;

    await page.getByTestId("tab-approvals").click();
    await page.getByTestId("decision-justification").fill("I approve my own request");
    await page.getByTestId("decision-submit").click();
    // the system refuses (and, to avoid disclosing policy, answers with a plain "not permitted";
    // the reason is in the audit trail)
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");
    await expect(page.getByTestId("approval-pending")).toBeVisible();
    expect(await deniedReasons()).toContain("SEC-51: the requester cannot approve their own request");
    const stored = await backend<{ decision?: string | null }>("approver", "GET", `/api/v1/investigations/approval-requests/${approvalId}`);
    expect(stored.body.decision ?? null).toBeNull();
  });

  test("a different approver decides, and the work can proceed", async ({ page }) => {
    await signIn(page, "approver");
    await page.getByTestId("nav-approvals").click();
    const card = page.getByTestId(`approval-${approvalId}`);
    await card.getByTestId("decision-justification").fill("Independent review done");
    await card.getByTestId("decision-submit").click();
    await expect(card.getByTestId("approval-decision")).toContainText("Approved");
  });

  test("a claimant who is also a verifier cannot verify their own action; a different verifier can", async ({ page }) => {
    // Peter defines an attestation requirement for the action
    await signIn(page, "lead");
    await openInvestigation(page, morgan, "verification");
    await page.getByTestId("define-requirement").click();
    await page.getByTestId("req-method").selectOption("INDEPENDENT_ATTESTATION");
    await page.getByTestId("req-statement").fill("The account of Morgan Ellis is disabled");
    await page.getByTestId("req-submit").click();
    await expect(page.getByTestId("requirement-latest")).toHaveText("Not yet verified");

    // Olivia does the work and claims it...
    await signIn(page, "dual");
    await openInvestigation(page, morgan, "actions");
    await page.getByTestId("claim-action").click();
    await page.getByTestId("claim-statement").fill("Disabled the account");
    await page.getByTestId("claim-submit").click();
    await expect(page.getByTestId("action-state")).toHaveText("Completed claimed");

    // ...and then, as a verifier, tries to attest to her own claim
    await page.getByTestId("tab-verification").click();
    await page.getByTestId("attest").click();
    await page.getByTestId("attest-statement").fill("I checked my own work");
    await page.getByTestId("evidence-add").click();
    await page.getByTestId("evidence-title").fill("My own screenshot");
    await page.getByTestId("evidence-save").click();
    await expect(page.getByTestId("evidence-picker")).toContainText("My own screenshot");
    await page.getByTestId("attest-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");
    expect(await deniedReasons()).toContain("SEC-50: the claimant of an action cannot verify it");
    await page.getByRole("button", { name: "Cancel" }).click();
    expect((await investigation("lead", morgan)).requirements[0].attempts).toBe(0);

    // a different verifier attests, citing evidence
    await signIn(page, "verifier");
    await openInvestigation(page, morgan, "verification");
    await page.getByTestId("attest").click();
    await page.getByTestId("attest-statement").fill("Checked the provider console: the account is disabled");
    await page.getByTestId("evidence-add").click();
    await page.getByTestId("evidence-title").fill("Provider console check");
    await page.getByTestId("evidence-save").click();
    await expect(page.getByTestId("evidence-picker")).toContainText("Provider console check");
    await page.getByTestId("attest-submit").click();
    await expect(page.getByTestId("requirement-latest")).toHaveText("Verified");
    await expect(page.getByTestId("attempt-row")).toContainText("Attested: Checked the provider console");
    await expect(page.getByTestId("investigation-state")).toHaveText("Verified");
  });

  test("the lead closes it as resolved now that it is verified", async ({ page }) => {
    await signIn(page, "lead");
    await openInvestigation(page, morgan, "outcome");
    await page.getByTestId("close-investigation").click();
    await page.getByTestId("close-summary").fill("Verified by an independent attestation");
    await page.getByTestId("close-submit").click();
    await expect(page.getByTestId("investigation-state")).toHaveText("Closed");
    await expect(page.getByTestId("outcome-kind")).toHaveText("Resolved verified");
  });

  test("an owner who is also a risk acceptor cannot accept the risk of their own investigation; another can", async ({ page }) => {
    await signIn(page, "lead");
    sasha = await takeUpFinding(page, "Sasha Novak");
    await page.getByTestId("tab-outcome").click();
    await page.getByTestId("propose-risk").click();
    await page.getByTestId("risk-justification").fill("Business owner accepts this for a quarter");
    await page.getByTestId("risk-expires").fill(await localInSeconds(page, 60 * 60 * 24 * 90));
    await page.getByTestId("risk-submit").click();
    await expect(page.getByTestId("risk-pending")).toBeVisible();

    await page.getByTestId("tab-approvals").click();
    await page.getByTestId("decision-justification").fill("I accept my own investigation's risk");
    await page.getByTestId("decision-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");
    expect((await deniedReasons()).filter((r) => /^SEC-5[12]/.test(r)).length).toBeGreaterThanOrEqual(2);
    expect((await investigation("lead", sasha)).state).toBe("AWAITING_APPROVAL"); // still waiting: the refusal changed nothing

    await signIn(page, "riskacceptor");
    await page.getByTestId("nav-approvals").click();
    const pending = page.getByTestId("pending-approvals");
    await pending.getByTestId("decision-justification").fill("Reviewed independently; accepted for the stated period");
    await pending.getByTestId("decision-submit").click();
    await expect.poll(async () => (await investigation("lead", sasha)).outcome, { timeout: 30_000 }).toBe("RISK_ACCEPTED");
  });

  test("an authorised person can reopen a closed investigation; the closure stays in the history", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, sasha, "outcome");
    await expect(page.getByTestId("outcome-kind")).toHaveText("Risk accepted");
    await page.getByTestId("reopen").click();
    await page.getByTestId("reopen-reason").fill("New information: the legal hold ended early");
    await page.getByTestId("reopen-submit").click();
    await expect(page.getByTestId("investigation-state")).toHaveText("Open");
    await expect(page.getByTestId("outcome-row")).toHaveCount(1);
    await expect(page.getByTestId("reopening-row")).toContainText("Priya Raman");

    // and an auditor cannot reopen anything
    await signIn(page, "auditor");
    await openInvestigation(page, morgan, "outcome");
    await page.getByTestId("reopen").click();
    await page.getByTestId("reopen-reason").fill("Auditors only read");
    await page.getByTestId("reopen-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");

    // the auditor can see every refusal, and why, in the audit history
    await page.getByRole("button", { name: "Cancel" }).click();
    await page.getByTestId("nav-audit").click();
    const denied = page.getByTestId("audit-table").locator("tr", { hasText: "DENIED" }).filter({ hasText: "investigation.approval.decide" }).first();
    await expect(denied).toBeVisible();
    await denied.click();
    await expect(page.getByTestId("audit-table")).toContainText("SEC-5");
  });
});
