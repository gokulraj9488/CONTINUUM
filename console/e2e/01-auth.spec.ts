import { expect, test } from "@playwright/test";
import { persona, signIn, signOut } from "./helpers";

test("an unauthenticated visitor is sent to sign in and sees the demonstration people", async ({ page }) => {
  await page.context().clearCookies();
  await page.goto("/investigations");
  await expect(page).toHaveURL(/\/login/);
  await expect(page.getByTestId("persona-analyst")).toBeVisible();
  await expect(page.getByTestId("persona-other")).toBeVisible();
});

test("a person signs in, sees who they are, and signing out ends the session", async ({ page }) => {
  await signIn(page, "analyst");
  await expect(page.getByTestId("whoami")).toContainText("Priya Raman");
  await expect(page.getByTestId("whoami")).toContainText("Security analyst");
  await signOut(page);
  await page.goto("/dashboard");
  await expect(page).toHaveURL(/\/login/);
});

test("a pasted bearer token is checked by the backend before it is accepted", async ({ page }) => {
  await page.context().clearCookies();
  await page.goto("/login");
  await page.getByText("Sign in with a bearer token").click();
  await page.getByTestId("token-input").fill("aaaaaaaaaaaaaaaa.bbbbbbbbbbbbbbbb.cccccccccccccccc");
  await page.getByTestId("token-submit").click();
  await expect(page.getByTestId("login-error")).toContainText("TOKEN_REJECTED");
  await expect(page).toHaveURL(/\/login/);

  await page.getByTestId("token-input").fill(persona("analyst").token);
  await page.getByTestId("token-submit").click();
  await expect(page.getByTestId("whoami")).toContainText("analyst@northwind.demo");
});

test("the bearer token never reaches page scripts", async ({ page, context }) => {
  await signIn(page, "analyst");
  const cookies = await context.cookies();
  const session = cookies.find((c) => c.name === "ct_session");
  expect(session?.httpOnly).toBe(true);
  expect(session?.sameSite).toBe("Strict");
  expect(await page.evaluate(() => document.cookie)).toBe("");
  expect(await page.content()).not.toContain(persona("analyst").token);
  // not even the token of the person who is signed in is kept in the page's storage
  expect(await page.evaluate(() => JSON.stringify({ ...localStorage, ...sessionStorage }))).not.toContain("eyJ");
});

test("the proxy forwards only what the console needs, and state-changing calls need the console header", async ({ page, request }) => {
  await signIn(page, "analyst");
  const notForwarded = await page.request.get("/api/backend/api/v1/platform/policy-rollouts");
  expect(notForwarded.status()).toBe(404);
  expect((await notForwarded.json()).code).toBe("PROXY_PATH_NOT_ALLOWED");

  const oddPath = await page.request.get("/api/backend/api/v1/investigations/not.an.identifier");
  expect(oddPath.status()).toBe(404);
  expect((await oddPath.json()).code).toBe("PROXY_PATH_NOT_ALLOWED");

  const noHeader = await page.request.post("/api/backend/api/v1/investigations/00000000-0000-0000-0000-000000000000/start", { data: {} });
  expect(noHeader.status()).toBe(403);
  expect((await noHeader.json()).code).toBe("CSRF_HEADER_MISSING");

  // without a session even a permitted path is refused by the console itself
  const anonymous = await request.get("/api/backend/api/v1/investigations");
  expect(anonymous.status()).toBe(401);
  expect((await anonymous.json()).code).toBe("NOT_SIGNED_IN");
});
