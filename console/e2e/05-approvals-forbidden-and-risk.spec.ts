import { expect, test } from "@playwright/test";
import { backend, investigation, investigationIdByTitle, localInSeconds, openInvestigation, persona, signIn } from "./helpers";

// Slow-host knob, as in playwright.config.ts. The acceptance's lifetime and the waits for it scale together, so a slow
// host that waits longer for the page cannot let the acceptance run out before the test has looked at it.
const SCALE = Math.max(1, Number(process.env.E2E_TIMEOUT_SCALE ?? "1") || 1);

type Approval = { decision?: string | null; approverId?: string | null; packageHash: string };

/**
 * The critical investigation (Alex Rivera, a privileged account). A critical action waits for an
 * approval. People who should not decide are refused by the server and the refusal is shown; the
 * approver decides against the fixed decision package; then the analyst proposes accepting the risk,
 * a risk acceptor accepts with an expiry, and when the acceptance expires the investigation reopens
 * by itself.
 */
test.describe.serial("approvals, forbidden actions and risk acceptance", () => {
  let id = "";
  let approvalId = "";
  let hash = "";

  test.beforeAll(async () => {
    id = await investigationIdByTitle("analyst", "Alex");
    const inv = await investigation("analyst", id);
    approvalId = inv.actions[0].approvalRequestId!;
    hash = (await backend<Approval>("approver", "GET", `/api/v1/investigations/approval-requests/${approvalId}`)).body.packageHash;
  });

  test("an analyst can see the pending approval, but the system refuses their decision", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, id, "approvals");
    await expect(page.getByTestId("approval-pending")).toBeVisible();
    await page.getByTestId("decision-justification").fill("I would like to approve this");
    await page.getByTestId("decision-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");
    await expect(page.getByTestId("toast-error")).toContainText("Not permitted");
    await expect(page.getByTestId("approval-pending")).toBeVisible();
    const stored = await backend<Approval>("approver", "GET", `/api/v1/investigations/approval-requests/${approvalId}`);
    expect(stored.body.decision ?? null).toBeNull();
  });

  test("people are refused what their role does not allow, and are told so", async ({ page }) => {
    // the IAM administrator may not plan remediation
    await signIn(page, "iam");
    await openInvestigation(page, id, "actions");
    await page.getByTestId("request-action").click();
    await page.getByTestId("action-description").fill("Do something else");
    await page.getByTestId("action-assignee").selectOption({ label: "Imran Qureshi" });
    await page.getByTestId("action-criteria").fill("Something else is done");
    await page.getByTestId("action-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");
    await page.getByRole("button", { name: "Cancel" }).click();

    // the approver may not close an investigation, read findings or read the audit history
    await signIn(page, "approver");
    await openInvestigation(page, id, "outcome");
    await page.getByTestId("close-investigation").click();
    await page.getByTestId("close-kind").selectOption("FALSE_POSITIVE");
    await page.getByTestId("close-summary").fill("Not a problem");
    await page.getByTestId("close-submit").click();
    await expect(page.getByTestId("form-error")).toContainText("FORBIDDEN");
    await page.getByRole("button", { name: "Cancel" }).click();
    await page.getByTestId("nav-audit").click();
    await expect(page.getByTestId("forbidden-panel")).toBeVisible();

    // an analyst may not export the evidentiary record (auditors may)
    await signIn(page, "analyst");
    await openInvestigation(page, id, "audit");
    await page.getByTestId("export").click();
    await expect(page.getByTestId("toast-error")).toContainText("Not permitted");

    expect((await investigation("analyst", id)).state).toBe("AWAITING_APPROVAL");
  });

  test("the approver reviews the fixed decision package, decides against its fingerprint, and the decision is final", async ({ page }) => {
    await signIn(page, "approver");
    await page.getByTestId("nav-approvals").click();
    const card = page.getByTestId(`approval-${approvalId}`);
    await expect(card).toContainText("Alex Rivera");
    await expect(card).toContainText("Critical");
    await expect(card.getByTestId("package-hash")).toHaveText(hash);
    await card.getByTestId("decision-justification").fill("Reviewed; the account must be disabled today");
    await card.getByTestId("decision-submit").click();
    await expect(card.getByTestId("approval-decision")).toContainText("Approved");

    const stored = await backend<Approval>("approver", "GET", `/api/v1/investigations/approval-requests/${approvalId}`);
    expect(stored.body.decision).toBe("APPROVED");
    expect(stored.body.approverId).toBe(persona("approver").actorId);
    expect(stored.body.packageHash).toBe(hash);
    await expect.poll(async () => (await investigation("analyst", id)).state).toBe("AWAITING_ACTION");

    // a second decision cannot overwrite it
    const again = await backend<{ code: string }>("approver", "POST", `/api/v1/investigations/approval-requests/${approvalId}/decision`, {
      decision: "REJECTED",
      justification: "changed my mind",
      packageHash: hash,
    });
    expect(again.status).toBe(409);
    expect(again.body.code).toBe("ALREADY_DECIDED");
  });

  test("the analyst proposes accepting the risk with an expiry; a risk acceptor decides", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, id, "outcome");
    await page.getByTestId("propose-risk").click();
    await page.getByTestId("risk-justification").fill("The account must stay for a legal hold review");
    await page.getByTestId("risk-expires").fill(await localInSeconds(page, 55 * SCALE));
    await page.getByTestId("risk-submit").click();
    await expect(page.getByTestId("risk-pending")).toBeVisible();

    await signIn(page, "riskacceptor");
    await page.getByTestId("nav-approvals").click();
    const pending = page.getByTestId("pending-approvals");
    await expect(pending).toContainText("Outcome");
    await expect(pending.getByTestId("approval-expiry")).toBeVisible();
    await pending.getByTestId("decision-justification").fill("Accepted until the legal hold review ends");
    await pending.getByTestId("decision-submit").click();
    // The decided card leaves the pending list, so this is only a short, optional look at it.
    await expect(pending.getByTestId("approval-decision")).toContainText("Approved", { timeout: 5_000 }).catch(() => undefined);

    await expect.poll(async () => (await investigation("analyst", id)).outcome, { timeout: 30_000 * SCALE }).toBe("RISK_ACCEPTED");
  });

  test("the closure as risk accepted is recorded with its expiry and is not a resolution", async ({ page }) => {
    await signIn(page, "analyst");
    await openInvestigation(page, id, "outcome");
    await expect(page.getByTestId("investigation-state")).toHaveText("Closed");
    await expect(page.getByTestId("outcome-kind")).toHaveText("Risk accepted");
    await expect(page.getByTestId("outcome-row")).toHaveCount(1);
    await expect(page.getByTestId("outcome-row")).toContainText("in force");
  });

  test("when the acceptance expires the investigation reopens by itself and the earlier closure stays in the history", async ({ page }) => {
    await expect.poll(async () => (await investigation("analyst", id)).state, { timeout: 90_000 * SCALE, intervals: [2000] }).toBe("OPEN");

    await signIn(page, "analyst");
    await openInvestigation(page, id, "outcome");
    await expect(page.getByTestId("investigation-state")).toHaveText("Open");
    await expect(page.getByTestId("outcome-row")).toHaveCount(1);
    await expect(page.getByTestId("outcome-row")).toContainText("expired");
    await expect(page.getByTestId("reopening-row")).toContainText("Automatically");
    await expect(page.getByTestId("reopening-row")).toContainText("Risk acceptance expired");
    await page.getByTestId("tab-timeline").click();
    await expect(page.getByTestId("timeline").locator('tr[data-kind="REOPENED_BY_RULE"]')).toHaveCount(1);
  });
});
