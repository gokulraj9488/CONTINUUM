import { expect, test, type Page } from "@playwright/test";
import { backend, idFromUrl, signIn } from "./helpers";

/**
 * Phase 5 through the console, against the real backend and the deterministic stub model: the AI
 * panel of a finding (advisory label, claims and hypotheses, citations, provenance, trace), human
 * rating, scope suggestions a person applies, the draft narrative a person edits, the auditor's
 * read-only view, AI settings (provider switch, budget notice) and the kill switch. Every enrichment
 * shown was produced by the backend pipeline; nothing here is mocked.
 */

type Finding = { findingId: string; rootEntityId: string; ruleKey: string };

async function findingOf(personText: string): Promise<string> {
  const r = await backend<Finding[]>("analyst", "GET", "/api/v1/intelligence/findings?limit=200");
  for (const f of r.body) {
    const facts = await backend<{ entries: { predicate: string; effective?: { valueJson: string } }[] }>("analyst", "GET", `/api/v1/memory/entities/${f.rootEntityId}/facts`);
    const name = facts.body.entries.find((e) => e.predicate === "display_name")?.effective?.valueJson ?? "";
    if (name.includes(personText)) return f.findingId;
  }
  throw new Error(`no finding for ${personText}`);
}

async function openFinding(page: Page, id: string) {
  await page.goto(`/findings/${id}`);
  await expect(page.getByTestId("finding-title")).toBeVisible();
}

test.describe.serial("AI enrichment through the console", () => {
  let findingId = "";

  test("a finding shows the rule's result and, separately labelled, the AI consequence analysis with citations and provenance", async ({ page }) => {
    await signIn(page, "analyst");
    findingId = await findingOf("Alex Rivera");
    await openFinding(page, findingId);
    await expect(page.getByTestId("finding-assessment")).toHaveText("Open assessed");
    await expect(page.getByTestId("ai-label-CONSEQUENCE_ANALYSIS")).toHaveText("AI-generated, advisory");
    await expect(page.getByTestId("ai-status-CONSEQUENCE_ANALYSIS")).toHaveText("Completed");
    const statements = page.getByTestId("statements-CONSEQUENCE_ANALYSIS").locator("li[data-testid^='statement-']");
    await expect(statements.first()).toBeVisible();
    expect(await statements.count()).toBeGreaterThan(1);
    await expect(page.locator("li[data-kind='CLAIM']").first()).toBeVisible();
    await expect(page.locator("li[data-kind='HYPOTHESIS']").first()).toContainText("hypothesis");
    await expect(page.getByTestId("provenance").first()).toContainText("stub · stub-model-1");
    await expect(page.getByTestId("provenance").first()).toContainText("template consequence-analysis v1");
    await expect(page.getByTestId("uncertainty").first()).toBeVisible();
    // A cited fact resolves to the record it stands for, through the viewer's own read permission.
    await page.locator("[data-testid^='cite-F']").first().click();
    await expect(page.locator("[data-testid^='cite-detail-F']").first()).toContainText("Fact:");
    await expect(page.getByTestId("ai-status-SIMILAR_CASES")).toBeVisible();
    await expect(page.getByTestId("ai-status-SCOPE_SUGGESTION")).toBeVisible();
  });

  test("the explainability trace shows the package hash, the model, the template, the routing, validation and usage", async ({ page }) => {
    await signIn(page, "analyst");
    await openFinding(page, findingId);
    await page.getByTestId("view-trace-CONSEQUENCE_ANALYSIS").click();
    await expect(page.getByTestId("trace-summary")).toBeVisible();
    await expect(page.getByTestId("package-hash")).toHaveText(/^[0-9a-f]{64}$/);
    await expect(page.getByTestId("trace-model")).toContainText("stub-model-1");
    await expect(page.getByTestId("trace-template")).toContainText("consequence-analysis v1");
    await expect(page.getByTestId("trace-routing")).toContainText("Routed");
    await expect(page.getByTestId("trace-outcome")).toContainText("Accepted");
    await expect(page.getByTestId("trace-usage")).toContainText("tokens");
    await page.getByTestId("tab-attempts").click();
    await expect(page.getByTestId("trace-attempts")).toContainText("stub · stub-model-1");
    await page.getByTestId("tab-package").click();
    await expect(page.getByText("NEVER_INCLUDED")).toBeVisible();
    // Analysts never see the raw model output.
    await expect(page.getByTestId("tab-raw")).toHaveCount(0);
  });

  test("a person rates a statement and adds a correction; it is kept as their own statement", async ({ page }) => {
    await signIn(page, "analyst");
    await openFinding(page, findingId);
    const form = page.getByTestId("rating-form").first();
    await form.getByTestId("rating-statement").selectOption({ index: 1 });
    await form.getByTestId("rating-value").selectOption("USEFUL_WITH_ERRORS");
    await form.getByTestId("rating-correction").fill("The exposure window is overstated: the account was unused.");
    await form.getByTestId("rating-submit").click();
    await expect(page.getByTestId("feedback-list").first()).toContainText("Priya Raman");
    await expect(page.getByTestId("feedback-list").first()).toContainText("overstated");
  });

  test("the auditor reads everything including the raw output, and can rate nothing", async ({ page }) => {
    await signIn(page, "auditor");
    await openFinding(page, findingId);
    await expect(page.getByTestId("ai-status-CONSEQUENCE_ANALYSIS")).toHaveText("Completed");
    await expect(page.getByTestId("rating-readonly").first()).toContainText("Auditors read");
    await expect(page.getByTestId("rating-form")).toHaveCount(0);
    await expect(page.getByTestId("rerun-CONSEQUENCE_ANALYSIS")).toHaveCount(0);
    await page.getByTestId("view-trace-CONSEQUENCE_ANALYSIS").click();
    await page.getByTestId("tab-raw").click();
    await expect(page.getByTestId("raw-output-1")).toContainText('"statements"');
    // The backend, not the console, is what refuses an auditor's rating.
    const list = await backend<{ capabilities: { capability: string; latestEnrichment?: { enrichmentId: string } }[] }>("auditor", "GET", `/api/v1/enrichment/enrichments?subjectKind=FINDING&subjectId=${findingId}`);
    const e = list.body.capabilities.find((c) => c.capability === "CONSEQUENCE_ANALYSIS")?.latestEnrichment?.enrichmentId;
    const refused = await backend("auditor", "POST", `/api/v1/enrichment/enrichments/${e}/feedback`, { rating: "USEFUL_CORRECT" });
    expect(refused.status).toBe(403);
  });

  test("scope suggestions are advisory: the analyst adds one to the scope, as themselves", async ({ page }) => {
    await signIn(page, "analyst");
    await page.getByTestId("nav-investigations").click();
    await page.getByTestId("investigations-table").getByText("Alex Rivera").first().click();
    await expect(page.getByTestId("investigation-title")).toBeVisible();
    const id = idFromUrl(page);
    await expect(page.getByTestId("overview-ai")).toContainText("AI-generated, advisory");
    const suggestions = page.getByTestId("scope-suggestions");
    await expect(suggestions).toBeVisible();
    const add = page.locator("[data-testid^='add-scope-']").first();
    await expect(add).toBeVisible();
    const before = (await backend<{ scopeEntityIds: string[] }>("analyst", "GET", `/api/v1/investigations/${id}`)).body.scopeEntityIds.length;
    await add.click();
    await expect(page.getByTestId("scope-suggestions").getByText("In scope").first()).toBeVisible();
    const after = await backend<{ scopeEntityIds: string[] }>("analyst", "GET", `/api/v1/investigations/${id}`);
    expect(after.body.scopeEntityIds.length).toBe(before + 1);
    // The change is the analyst's own audited command, not the AI's.
    const audit = await backend<{ commandType: string; actorType: string; outcome: string }[]>("auditor", "GET", "/api/v1/audit/records?limit=1000");
    const last = audit.body.filter((r) => r.commandType === "investigation.details" || r.commandType === "investigation.update").pop();
    expect(last?.actorType).toBe("HUMAN");
  });

  test("a draft narrative is made only on request and only fills the close dialog when the person chooses to use it", async ({ page }) => {
    await signIn(page, "analyst");
    await page.getByTestId("nav-investigations").click();
    await page.getByTestId("investigations-table").getByText("Alex Rivera").first().click();
    await page.getByTestId("tab-outcome").click();
    await expect(page.getByTestId("ai-status-DRAFT_NARRATIVE")).toHaveText("Not run");
    await page.getByTestId("request-narrative").click();
    await expect(page.getByTestId("ai-status-DRAFT_NARRATIVE")).toHaveText("Completed", { timeout: 30_000 });
    await expect(page.getByTestId("section-SUMMARY")).toBeVisible();
    await page.getByTestId("use-draft").click();
    await expect(page.getByTestId("close-summary")).toHaveValue(/Summary:/);
    // The labels, citations and provenance survive into the draft (this investigation's narrative
    // has only supported statements; the hypothesis label is covered by narrative-draft.test.ts).
    await expect(page.getByTestId("close-summary")).toHaveValue(/AI-generated draft, advisory/);
    await expect(page.getByTestId("close-summary")).toHaveValue(/\[Supported\] .*\(cites /);
    await page.getByRole("button", { name: "Cancel" }).click();
  });

  test("the tenant administrator switches the provider in AI settings; the next enrichment shows it; an analyst is refused", async ({ page }) => {
    await signIn(page, "analyst");
    await page.goto("/ai-settings");
    await expect(page.getByTestId("forbidden-panel")).toBeVisible();

    await signIn(page, "admin");
    await page.goto("/ai-settings");
    await expect(page.getByTestId("policy-enabled")).toBeChecked();
    await expect(page.getByTestId("budget-state")).toHaveText("Normal");
    await expect(page.getByTestId("catalogue")).toContainText("stub-model-2");
    await page.getByTestId("route-CONSEQUENCE_ANALYSIS-0").selectOption("stub-b");
    await page.getByTestId("route-CONSEQUENCE_ANALYSIS-1").selectOption("");
    await page.getByTestId("policy-save").click();
    await expect(page.getByText("AI policy saved")).toBeVisible();

    await signIn(page, "analyst");
    await openFinding(page, findingId);
    await page.getByTestId("rerun-CONSEQUENCE_ANALYSIS").click();
    await expect(page.getByTestId("provenance").first()).toContainText("stub-b · stub-model-2", { timeout: 30_000 });
    const audit = await backend<{ commandType: string; details?: string }[]>("auditor", "GET", "/api/v1/audit/records?limit=1000");
    const change = audit.body.filter((r) => r.commandType === "ai.policy.update").pop();
    expect(change?.details).toContain("routes.CONSEQUENCE_ANALYSIS");
  });

  test("a used-up budget shows a visible notice and skips new enrichment; findings are unaffected", async ({ page }) => {
    await signIn(page, "admin");
    await page.goto("/ai-settings");
    const used = Number((await page.getByTestId("budget-tokens-used").textContent())!.split(" of ")[0].replace(/,/g, ""));
    await page.getByTestId("budget-tokens").fill(String(used));
    await page.getByTestId("policy-save").click();
    await expect(page.getByText("AI policy saved")).toBeVisible();
    await page.goto("/dashboard");
    await expect(page.getByTestId("budget-notice")).toHaveAttribute("data-state", "EXHAUSTED");
    await expect(page.getByTestId("budget-notice")).toContainText("used up");

    await signIn(page, "analyst");
    await openFinding(page, findingId);
    await page.getByTestId("rerun-CONSEQUENCE_ANALYSIS").click();
    await expect(page.getByTestId("ai-status-CONSEQUENCE_ANALYSIS")).toHaveText("Skipped: AI budget used up", { timeout: 30_000 });
    await expect(page.getByTestId("finding-assessment")).toHaveText("Open assessed");

    await signIn(page, "admin");
    await page.goto("/ai-settings");
    await page.getByTestId("budget-tokens").fill("2000000");
    await page.getByTestId("policy-save").click();
    await expect(page.getByText("AI policy saved")).toBeVisible();
  });

  test("the tenant kill switch stops every enrichment and says so; a person from another tenant sees nothing of it", async ({ page }) => {
    await signIn(page, "admin");
    await page.goto("/ai-settings");
    await page.getByTestId("policy-enabled").uncheck();
    await page.getByTestId("policy-save").click();
    await expect(page.getByText("AI policy saved")).toBeVisible();
    await signIn(page, "analyst");
    await openFinding(page, findingId);
    await expect(page.getByTestId("ai-off-banner")).toContainText("switched off for this tenant");
    await signIn(page, "admin");
    await page.goto("/ai-settings");
    await page.getByTestId("policy-enabled").check();
    await page.getByTestId("policy-save").click();
    await expect(page.getByText("AI policy saved")).toBeVisible();

    const other = await backend<{ capabilities: { latestEnrichment?: unknown; latestRequest?: unknown }[] }>("other", "GET", `/api/v1/enrichment/enrichments?subjectKind=FINDING&subjectId=${findingId}`);
    expect(other.status).toBe(200);
    expect(other.body.capabilities.every((c) => !c.latestEnrichment && !c.latestRequest)).toBe(true);
  });
});
