import crypto from "node:crypto";
import { expect, test, type Page } from "@playwright/test";

/**
 * The authenticated product in its isolated test environment (ops/product/docker-compose.product.yml):
 * the first platform administrator signs in and must enrol an authenticator, creates an organisation,
 * invites a person who creates an account through the link; product roles decide what each sees and may
 * do (the API enforces it); a role change and a suspension take effect at once; the workspace screens open.
 *
 * Needs PRODUCT_ADMIN_EMAIL and PRODUCT_ADMIN_PASSWORD (generated per run by
 * ops/product/generate-product-keys.sh). Never runs against the public reviewer demo.
 */

const ADMIN_EMAIL = process.env.PRODUCT_ADMIN_EMAIL ?? "";
const ADMIN_PASSWORD = process.env.PRODUCT_ADMIN_PASSWORD ?? "";
const SLUG = `org-${Date.now().toString(36)}`;
const ORG = `Acme Assurance ${SLUG}`;
const ANALYST = `analyst.${SLUG}@product.test`;
const ANALYST_PASSWORD = "Analyst-Long-Passphrase-2026";

function base32(s: string): Buffer {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = 0;
  let value = 0;
  const out: number[] = [];
  for (const c of s.replace(/=+$/, "")) {
    value = (value << 5) | alphabet.indexOf(c);
    bits += 5;
    if (bits >= 8) {
      out.push((value >>> (bits - 8)) & 0xff);
      bits -= 8;
    }
  }
  return Buffer.from(out);
}

function totp(secret: string): string {
  const step = Math.floor(Date.now() / 1000 / 30);
  const msg = Buffer.alloc(8);
  msg.writeBigUInt64BE(BigInt(step));
  const h = crypto.createHmac("sha1", base32(secret)).update(msg).digest();
  const o = h[h.length - 1] & 0x0f;
  const bin = ((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3];
  return String(bin % 1_000_000).padStart(6, "0");
}

async function signIn(page: Page, email: string, password: string) {
  await page.goto("/login");
  await expect(page.getByTestId("product-login")).toBeVisible();
  await page.getByTestId("login-email").fill(email);
  await page.getByTestId("login-password").fill(password);
  await page.getByTestId("login-submit").click();
}

let inviteLink = "";

test.describe.serial("the authenticated product (isolated environment)", () => {
  test.skip(!ADMIN_EMAIL || !ADMIN_PASSWORD, "product environment credentials are not set");

  test("a wrong password is refused with a uniform message", async ({ page }) => {
    await signIn(page, ADMIN_EMAIL, "Not-The-Password-12345");
    await expect(page.getByTestId("auth-error")).toContainText("not correct");
  });

  test("the full product has no demonstration page, and no session answers 401 (BUG-01, BUG-02)", async ({ request }) => {
    const demo = await request.get("/demo");
    expect(demo.status()).toBe(404);
    expect(await demo.text()).not.toContain("Before you start");
    const session = await request.get("/api/auth/session");
    expect(session.status()).toBe(401);
  });

  test("the sign-in form cannot be submitted before the page's scripts are ready", async ({ browser }) => {
    const context = await browser.newContext({ javaScriptEnabled: false, ignoreHTTPSErrors: true });
    const page = await context.newPage();
    await page.goto("/login");
    await expect(page.getByTestId("login-email")).toBeDisabled();
    await expect(page.getByTestId("login-password")).toBeDisabled();
    await expect(page.getByTestId("login-submit")).toBeDisabled();
    await context.close();
  });

  test("the first administrator must enrol an authenticator, then creates an organisation", async ({ page }) => {
    await signIn(page, ADMIN_EMAIL, ADMIN_PASSWORD);
    await expect(page).toHaveURL(/\/login\/mfa/);
    const secret = (await page.getByTestId("mfa-secret").textContent())?.trim() ?? "";
    expect(secret.length).toBeGreaterThan(20);
    await page.getByTestId("mfa-code").fill(totp(secret));
    await page.getByTestId("mfa-submit").click();
    await expect(page.getByTestId("recovery-codes")).toBeVisible();
    await page.getByTestId("recovery-continue").click();
    await expect(page.getByTestId("organisation-select")).toBeVisible();
    await page.getByTestId("org-name").fill(ORG);
    await page.getByTestId("org-slug").fill(SLUG);
    await page.getByTestId("org-create").click();
    await expect(page).toHaveURL(/\/dashboard/);
    await expect(page.getByTestId("current-organisation")).toHaveText(ORG);
    // Organisation administration appears for the owner.
    await expect(page.getByTestId("nav-settings-members")).toBeVisible();
    await page.context().storageState({ path: "test-results/product-admin.json" });
  });

  test("the owner invites a risk analyst, who joins through the link", async ({ page, browser }) => {
    await page.context().addCookies((await import("node:fs")).existsSync("test-results/product-admin.json") ? JSON.parse((await import("node:fs")).readFileSync("test-results/product-admin.json", "utf8")).cookies : []);
    await page.goto("/settings/members");
    await page.getByTestId("invite-email").fill(ANALYST);
    await page.getByTestId("invite-role").selectOption("RISK_ANALYST");
    await page.getByTestId("invite-submit").click();
    inviteLink = (await page.getByTestId("invite-link").textContent())?.trim() ?? "";
    expect(inviteLink).toContain("/invite?token=");

    const visitor = await browser.newContext();
    const p2 = await visitor.newPage();
    await p2.goto(new URL(inviteLink).pathname + new URL(inviteLink).search);
    await expect(p2.getByTestId("invitation")).toContainText(ORG);
    await p2.getByTestId("invitation-name").fill("Riley Analyst");
    await p2.getByTestId("invitation-password").fill(ANALYST_PASSWORD);
    await p2.getByTestId("invitation-register").click();
    await expect(p2.getByTestId("organisation-select")).toBeVisible();
    await p2.getByTestId(`choose-${SLUG}`).click();
    await expect(p2).toHaveURL(/\/dashboard/);
    // An analyst sees no organisation administration controls; the API would refuse them anyway.
    await p2.goto("/settings/members");
    await expect(p2.getByTestId("members-table")).toBeVisible();
    await expect(p2.getByTestId("invite-submit")).toHaveCount(0);
    // The workspace screens open with their own data or an explanation.
    for (const path of ["/evidence", "/change-intelligence", "/recommendations", "/decisions", "/verification", "/integrations", "/audit"]) {
      await p2.goto(path);
      await expect(p2.locator("h1")).toBeVisible();
      await expect(p2.getByText("Something went wrong")).toHaveCount(0);
    }
    await visitor.close();
  });

  // MEM-06: an entity as it was, and as it was known, between an import and the import that corrected it.
  test("a corrected fact can be read as it was and as it was known, with its relationships", async ({ browser }) => {
    test.setTimeout(120_000);
    const context = await browser.newContext();
    const page = await context.newPage();
    await signIn(page, ANALYST, ANALYST_PASSWORD);
    await expect(page).toHaveURL(/\/select|\/dashboard/);
    if (page.url().includes("/select")) await page.getByTestId(`choose-${SLUG}`).click();
    await expect(page).toHaveURL(/\/dashboard/);

    const importFile = async (name: string) => {
      await page.goto("/memory");
      await page.getByTestId("grc-file").setInputFiles(`../docs/acceptance-samples/${name}`);
      await page.getByTestId("grc-import").click();
      await expect(page.getByTestId("grc-result")).toContainText("8 facts recorded · 0 unchanged");
    };
    // The local time a person would type, to the second, so the test need not wait for whole minutes.
    const localNow = () =>
      page.evaluate(() => {
        const d = new Date();
        return new Date(d.getTime() - d.getTimezoneOffset() * 60_000).toISOString().slice(0, 19);
      });
    const before = await localNow();
    await page.waitForTimeout(2_000);
    await importFile("memory-v1.csv");
    await page.waitForTimeout(2_000);
    const between = await localNow();
    await page.waitForTimeout(2_000);
    await importFile("memory-v2.csv");

    await page.getByTestId("grc-items").locator("tr", { hasText: "CTL-1" }).getByRole("link", { name: "Open" }).click();
    const facts = page.getByTestId("memory-facts");
    await expect(facts).toContainText("within four hours");
    await expect(page.getByTestId("memory-superseded")).toContainText("within one day");

    for (const [mode, title] of [["WORLD_AT", /Facts as true at/], ["KNEW_AT", /Facts as known at/]] as const) {
      await page.getByTestId("pit-mode").selectOption(mode);
      await page.getByTestId("pit-at").fill(between);
      await page.getByTestId("pit-apply").click();
      await expect(page.getByText(title)).toBeVisible();
      await expect(facts).toContainText("within one day");
      await expect(facts).not.toContainText("within four hours");
      await expect(facts).toContainText("Access control policy");
      await expect(facts).toContainText("Unauthorised access by former staff");
      await expect(page.getByTestId("memory-superseded")).toHaveCount(0);

      await page.getByTestId("pit-at").fill(before);
      await page.getByTestId("pit-apply").click();
      await expect(page.getByText("No facts at this point in time")).toBeVisible();
    }

    // While the API is away the page says so, and loads by itself once the API is ready again.
    let away = true;
    await page.route("**/api/backend/api/v1/memory/entities/*/facts**", (route) =>
      away ? route.fulfill({ status: 502, json: { status: 502, code: "BACKEND_NOT_READY", detail: "The CONTINUUM API is not answering yet." } }) : route.continue(),
    );
    await page.getByTestId("pit-at").fill(between);
    await page.getByTestId("pit-apply").click();
    await expect(page.getByTestId("waiting-for-api")).toBeVisible();
    away = false;
    await expect(facts).toContainText("within one day", { timeout: 20_000 });
    await context.close();
  });

  // FR-A-02: the tenant administrator changes what a role may do, and gives a person a custom role.
  test("the owner creates a custom role with a reason and gives it to the analyst", async ({ page }) => {
    await page.context().addCookies(JSON.parse((await import("node:fs")).readFileSync("test-results/product-admin.json", "utf8")).cookies);
    await page.goto("/settings/roles");
    await expect(page.getByTestId("roles-table")).toBeVisible();
    await page.getByTestId("policy-change-kind").selectOption("GRANT");
    await page.getByTestId("policy-change-role").selectOption("__new");
    await page.getByTestId("policy-change-new-role").fill("custom_access_reviewer");
    const action = await page
      .getByTestId("policy-change-action")
      .locator("option")
      .evaluateAll((os) => os.map((o) => (o as HTMLOptionElement).value).find((v) => v.endsWith(".read")) ?? "");
    expect(action).not.toBe("");
    await page.getByTestId("policy-change-action").selectOption(action);
    // Without a reason nothing can be recorded.
    await expect(page.getByTestId("policy-change-submit")).toBeDisabled();
    await page.getByTestId("policy-change-reason").fill("Quarterly access reviews need read access");
    await page.getByTestId("policy-change-submit").click();
    await expect(page.getByTestId("role-custom_access_reviewer")).toContainText(action);
    await expect(page.getByTestId("policy-changes")).toContainText("Quarterly access reviews need read access");

    await page.goto("/settings/members");
    const row = page.getByTestId(`member-${ANALYST}`);
    await row.getByTestId("member-custom-roles").click();
    await page.getByTestId("custom-role-custom_access_reviewer").check();
    await page.getByTestId("custom-roles-reason").fill("Joins the access review rota");
    await page.getByTestId("custom-roles-save").click();
    await expect(row).toContainText(/custom[ _]?access[ _]?reviewer/i);
  });

  test("a role change and a suspension apply at once", async ({ page, browser }) => {
    await page.context().addCookies(JSON.parse((await import("node:fs")).readFileSync("test-results/product-admin.json", "utf8")).cookies);
    const visitor = await browser.newContext();
    const p2 = await visitor.newPage();
    await signIn(p2, ANALYST, ANALYST_PASSWORD);
    await expect(p2).toHaveURL(/\/select|\/dashboard/);

    await page.goto("/settings/members");
    const row = page.getByTestId(`member-${ANALYST}`);
    await row.getByTestId("member-role").selectOption("AUDITOR");
    await expect(row.getByTestId("member-role")).toHaveValue("AUDITOR");
    // The bundle changed with it: only the read-only role remains (the analyst role is revoked, not deleted).
    await expect(row).toContainText(/auditor[ _]?readonly/i);
    await expect(row).not.toContainText(/Analyst(?!.*Auditor)Active/);
    await row.getByTestId("member-suspend").click();
    await page.getByRole("button", { name: "Suspend" }).last().click();
    await expect(row.getByTestId("member-status")).toHaveText(/suspended/i);

    // The suspended member can no longer open the organisation.
    await p2.goto("/dashboard");
    await expect(p2).toHaveURL(/\/select/);
    await expect(p2.getByTestId(`choose-${SLUG}`)).toBeDisabled();
    await visitor.close();
  });

  // Acceptance bug 2026-12-15: the API created the organisation, but its answer came too late for the console.
  test("an organisation whose creation answer was lost is found, not created twice", async ({ page }) => {
    await page.context().addCookies(JSON.parse((await import("node:fs")).readFileSync("test-results/product-admin.json", "utf8")).cookies);
    const slug = `${SLUG}-late`;
    let creations = 0;
    await page.route("**/api/auth/organisations", async (route) => {
      creations++;
      const real = await route.fetch();
      expect(real.status()).toBe(201);
      await route.fulfill({ status: 504, json: { status: 504, code: "BACKEND_TIMEOUT", detail: "late", outcomeUnknown: true } });
    });
    await page.goto("/select");
    await page.getByTestId("org-name").fill("Late Answer");
    await page.getByTestId("org-slug").fill(slug);
    await page.getByTestId("org-create").click();
    await expect(page).toHaveURL(/\/dashboard/);
    await expect(page.getByTestId("current-organisation")).toHaveText("Late Answer");
    expect(creations).toBe(1);
    await page.goto("/select");
    await expect(page.getByTestId(`choose-${slug}`)).toHaveCount(1);
  });
});
