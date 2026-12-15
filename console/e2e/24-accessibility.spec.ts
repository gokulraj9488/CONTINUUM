import { readFileSync } from "node:fs";
import { expect, test, type Page } from "@playwright/test";

/**
 * Automated accessibility scan (axe-core, WCAG 2.0/2.1 A and AA rules) of the public pages and of every workspace screen
 * in a demonstration sandbox. This is a free, automated check: it finds a defined class of problems (contrast, names,
 * roles, landmarks, labels). It does NOT replace keyboard or screen-reader testing by a person and is not a conformance
 * claim. The test fails on any violation of impact "serious" or "critical"; lesser findings are attached to the report.
 */
const AXE = readFileSync(require.resolve("axe-core/axe.min.js"), "utf8");
const TAGS = ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"];

type Violation = { id: string; impact: string | null; help: string; nodes: { target: string[]; html?: string; any?: { data?: { fgColor?: string; bgColor?: string; contrastRatio?: number } }[] }[] };

async function scan(page: Page): Promise<Violation[]> {
  await page.addScriptTag({ content: AXE });
  return page.evaluate(async (tags) => {
    const r = await (window as any).axe.run(document, { runOnly: { type: "tag", values: tags } });
    return r.violations;
  }, TAGS);
}

const SCREENS = [
  "/dashboard", "/investigations", "/findings", "/assurance", "/memory", "/evidence", "/change-intelligence",
  "/approvals", "/recommendations", "/decisions", "/verification", "/integrations", "/audit", "/outdated", "/ai-settings",
];

test.describe.serial("accessibility scan (axe-core, automated)", () => {
  test("the public pages have no serious or critical violations", async ({ page }, info) => {
    await page.context().clearCookies();
    const found: Record<string, Violation[]> = {};
    for (const path of ["/", "/demo", "/login"]) {
      await page.goto(path, { waitUntil: "networkidle" });
      found[path] = await scan(page);
    }
    await info.attach("public-violations.json", { body: JSON.stringify(found, null, 1), contentType: "application/json" });
    const bad = Object.entries(found).flatMap(([p, v]) => v.filter((x) => x.impact === "serious" || x.impact === "critical").map((x) => `${p}: ${x.id} (${x.impact}) ${x.nodes.length} node(s) ${x.nodes[0]?.target.join(" ")}`));
    expect(bad, bad.join("\n")).toEqual([]);
  });

  test("every workspace screen has no serious or critical violations", async ({ page }, info) => {
    await page.context().clearCookies();
    await page.goto("/demo", { waitUntil: "networkidle" });
    await page.getByTestId("start-demo").click();
    await expect(page).toHaveURL(/\/dashboard\?tour=1/, { timeout: 120_000 });
    await page.getByRole("button", { name: /close|dismiss/i }).first().click({ timeout: 2_000 }).catch(() => undefined);
    const found: Record<string, Violation[]> = {};
    for (const path of SCREENS) {
      await page.goto(path, { waitUntil: "networkidle" });
      await expect(page.locator("main, [role=main]").first()).toBeVisible();
      found[path] = await scan(page);
    }
    await info.attach("workspace-violations.json", { body: JSON.stringify(found, null, 1), contentType: "application/json" });
    const all = Object.entries(found).flatMap(([p, v]) => v.map((x) => `${p}: ${x.id} (${x.impact}) ${x.nodes.length} node(s) ${x.nodes[0]?.target.join(" ")} ${x.nodes.map((n) => `${n.any?.[0]?.data?.fgColor}/${n.any?.[0]?.data?.bgColor}=${n.any?.[0]?.data?.contrastRatio}`).filter((v, i, a) => a.indexOf(v) === i).join(" ")}`));
    console.log("ACCESSIBILITY FINDINGS (all impacts):\n" + (all.join("\n") || "none"));
    const bad = all.filter((l) => /\((serious|critical)\)/.test(l));
    expect(bad, bad.join("\n")).toEqual([]);
  });
});
