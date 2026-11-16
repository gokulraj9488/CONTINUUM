import fs from "node:fs";
import path from "node:path";
import { expect, type Page } from "@playwright/test";

type Persona = { key: string; name: string; tenant: string; actorId: string; token: string };
type PersonaFile = { baseUrl: string; harnessUrl: string; personas: Persona[] };

const FILE = process.env.CONSOLE_PERSONAS_FILE ?? path.resolve(__dirname, "..", "..", "console-session", "personas.json");

export function environment(): PersonaFile {
  return JSON.parse(fs.readFileSync(FILE, "utf8")) as PersonaFile;
}

export function persona(key: string): Persona {
  const p = environment().personas.find((x) => x.key === key);
  if (!p) throw new Error(`No persona ${key}`);
  return p;
}

/** Signs in through the console's own sign-in page, as a person would. */
export async function signIn(page: Page, key: string): Promise<void> {
  // Leave the current page first: once the cookie is gone, its background polling would get a 401
  // and redirect to the sign-in page itself, racing this navigation (net::ERR_ABORTED).
  await page.goto("about:blank");
  await page.context().clearCookies();
  await page.goto("/login");
  await page.getByTestId(`persona-${key}`).click();
  await expect(page.getByTestId("whoami")).toBeVisible();
}

export async function signOut(page: Page): Promise<void> {
  await page.getByTestId("sign-out").click();
  await expect(page).toHaveURL(/\/login/);
}

/** A direct call to the backend with a persona's token. For checking facts, never for doing the work under test. */
export async function backend<T = unknown>(key: string, method: "GET" | "POST", apiPath: string, body?: unknown): Promise<{ status: number; body: T }> {
  const env = environment();
  const res = await fetch(`${env.baseUrl}${apiPath}`, {
    method,
    headers: { Authorization: `Bearer ${persona(key).token}`, "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  return { status: res.status, body: (text ? JSON.parse(text) : undefined) as T };
}

export type Inv = {
  investigationId: string;
  title: string;
  state: string;
  outcome?: string;
  actions: { actionId: string; state: string; approvalRequestId?: string }[];
  requirements: { requirementId: string; latestResult?: string; attempts: number; results: { result: string }[] }[];
  outcomes: { kind: string }[];
};

export async function investigationIdByTitle(key: string, text: string): Promise<string> {
  const r = await backend<{ investigationId: string; title: string }[]>(key, "GET", "/api/v1/investigations?limit=200");
  const hit = r.body.find((i) => i.title.includes(text));
  if (!hit) throw new Error(`No investigation titled like ${text}`);
  return hit.investigationId;
}

export async function investigation(key: string, id: string): Promise<Inv> {
  return (await backend<Inv>(key, "GET", `/api/v1/investigations/${id}`)).body;
}

/** The reasons the audit trail records for commands the system refused (outcome DENIED). */
export async function deniedReasons(): Promise<string[]> {
  const r = await backend<{ outcome: string; details?: string }[]>("auditor", "GET", "/api/v1/audit/records?limit=1000");
  return r.body.filter((x) => x.outcome === "DENIED").map((x) => (JSON.parse(x.details ?? "{}") as { reason?: string }).reason ?? "");
}

/** Opens an investigation page and waits for it to load. */
export async function openInvestigation(page: Page, id: string, tab = "overview"): Promise<void> {
  await page.goto(`/investigations/${id}?tab=${tab}`);
  await expect(page.getByTestId("investigation-title")).toBeVisible();
}

export function idFromUrl(page: Page): string {
  const m = page.url().match(/investigations\/([0-9a-f-]{36})/);
  if (!m) throw new Error(`Not an investigation page: ${page.url()}`);
  return m[1];
}

/** A local date-time (with seconds) the given number of seconds from now, as a datetime-local input wants it. */
export async function localInSeconds(page: Page, seconds: number): Promise<string> {
  return page.evaluate((s) => {
    const d = new Date(Date.now() + s * 1000);
    const p = (n: number) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
  }, seconds);
}

/** A local date-time (with seconds) for a given instant, in the browser's zone. */
export async function localOf(page: Page, iso: string): Promise<string> {
  return page.evaluate((i) => {
    const d = new Date(i);
    const p = (n: number) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
  }, iso);
}
