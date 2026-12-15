import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import type { SessionInfo } from "@/lib/types";

/**
 * The console's session. The browser holds one httpOnly, same-site cookie; the bearer token used
 * against the CONTINUUM API never reaches page scripts.
 *
 * Two ways to sign in:
 *  - "demo" sign-in: pick one of the synthetic people listed in the sign-in file that the console
 *    environment writes (CONSOLE_PERSONAS_FILE). The cookie holds only the person's key; the token
 *    stays in the file on the server. Disable with CONSOLE_DEMO=off.
 *  - paste a bearer token issued by the identity provider; the cookie then holds the token.
 *
 * This is a stand-in for an OpenID Connect sign-in, which is outside the scope of the console.
 * Authorisation is never decided here: every call carries the token and the backend decides.
 *
 * For any access beyond the developer's own machine, two settings close the demo sign-in:
 *  - CONSOLE_SESSION_SECRET (at least 32 characters): the cookie is signed (HMAC-SHA256) and an
 *    unsigned or altered cookie is refused, so a visitor cannot simply claim to be a demo person.
 *  - CONSOLE_DEMO_ACCESS_CODE: the demo sign-in asks for this code (shared out of band). It is
 *    refused unless the session secret is also set.
 */

export const COOKIE = "ct_session";

export type FilePersona = {
  key: string;
  name: string;
  title: string;
  role: string;
  tenant: string;
  actorId: string;
  token: string;
};

type PersonaFile = {
  baseUrl: string;
  harnessUrl?: string;
  personas: FilePersona[];
  directory?: Record<string, string>;
};

let cache: { mtime: number; file: PersonaFile } | null = null;

export function personaFilePath(): string {
  return (
    process.env.CONSOLE_PERSONAS_FILE ??
    path.resolve(process.cwd(), "..", "console-session", "personas.json")
  );
}

export function demoEnabled(): boolean {
  return process.env.CONSOLE_DEMO !== "off" && loadPersonaFile() !== null;
}

export function loadPersonaFile(): PersonaFile | null {
  if (process.env.CONSOLE_DEMO === "off") return null;
  try {
    const p = personaFilePath();
    const mtime = fs.statSync(/* turbopackIgnore: true */ p).mtimeMs;
    if (!cache || cache.mtime !== mtime) {
      cache = { mtime, file: JSON.parse(fs.readFileSync(/* turbopackIgnore: true */ p, "utf8")) as PersonaFile };
    }
    return cache.file;
  } catch {
    return null;
  }
}

export function apiBase(): string {
  return process.env.CONSOLE_API_BASE_URL ?? loadPersonaFile()?.baseUrl ?? "http://localhost:8080";
}

/**
 * The gateway header for calls from this console's server to the API. Set CONSOLE_API_GATEWAY_KEY
 * only where the API's address is reachable by others (for example two Render Free web services,
 * which cannot use a private network); the API then refuses every call without it except its health
 * probes. Empty when unset, as on a private network. The key never reaches the browser.
 */
export function gatewayHeaders(): Record<string, string> {
  const key = process.env.CONSOLE_API_GATEWAY_KEY;
  return key ? { "X-Continuum-Gateway-Key": key } : {};
}

export function harnessBase(): string | null {
  return process.env.CONSOLE_HARNESS_URL ?? loadPersonaFile()?.harnessUrl ?? null;
}

/**
 * p: a sign-in-file person; t: a pasted token; s, k, p: a demonstration sandbox, its secret, its person;
 * u, m: a product session token (opaque, server-side session) and the chosen membership.
 */
export type CookieValue = { p?: string; t?: string; s?: string; k?: string; u?: string; m?: string };

/** The cookie-signing key, or null when signing is off (local use only). Too short counts as off. */
export function sessionSecret(): string | null {
  const s = process.env.CONSOLE_SESSION_SECRET;
  return s && s.length >= 32 ? s : null;
}

/** True when the demo sign-in needs the shared access code. */
export function accessCodeRequired(): boolean {
  return !!process.env.CONSOLE_DEMO_ACCESS_CODE;
}

function digest(s: string): Buffer {
  return crypto.createHash("sha256").update(s, "utf8").digest();
}

/** Constant-time comparison with the configured access code. False when none is configured. */
export function accessCodeMatches(given: unknown): boolean {
  const expected = process.env.CONSOLE_DEMO_ACCESS_CODE;
  if (!expected || typeof given !== "string") return false;
  return crypto.timingSafeEqual(digest(given), digest(expected));
}

function sign(payload: string, secret: string): string {
  return crypto.createHmac("sha256", secret).update(payload, "utf8").digest("base64url");
}

export function encodeCookie(v: CookieValue): string {
  const payload = Buffer.from(JSON.stringify(v), "utf8").toString("base64url");
  const secret = sessionSecret();
  return secret ? payload + "." + sign(payload, secret) : payload;
}

export function decodeCookie(raw?: string | null): CookieValue | null {
  if (!raw) return null;
  let payload = raw;
  const secret = sessionSecret();
  if (secret) {
    const dot = raw.lastIndexOf(".");
    if (dot <= 0) return null;
    payload = raw.slice(0, dot);
    const given = Buffer.from(raw.slice(dot + 1), "utf8");
    const expected = Buffer.from(sign(payload, secret), "utf8");
    if (given.length !== expected.length || !crypto.timingSafeEqual(given, expected)) return null;
  }
  try {
    const v = JSON.parse(Buffer.from(payload, "base64url").toString("utf8")) as CookieValue;
    return typeof v === "object" && v !== null ? v : null;
  } catch {
    return null;
  }
}

/** The display name from a token's subject claim. The token is not verified here: the backend does that. */
export function subjectOf(token: string): string {
  try {
    const payload = JSON.parse(Buffer.from(token.split(".")[1], "base64url").toString("utf8"));
    return typeof payload.sub === "string" ? payload.sub : "Signed-in user";
  } catch {
    return "Signed-in user";
  }
}

export type ResolvedSession = { token: string; info: SessionInfo };

export async function resolveSession(raw?: string | null): Promise<ResolvedSession | null> {
  const c = decodeCookie(raw);
  if (!c) return null;
  if (c.u !== undefined) {
    // A product session is product or nothing; it never falls back to another mode.
    const { resolveProductSession } = await import("@/lib/server/product-session");
    return resolveProductSession(c.u, c.m);
  }
  if (c.s !== undefined) {
    // A demonstration cookie is complete or it is nothing; it never falls back to another mode.
    if (!c.s || !c.k || !c.p) return null;
    const { sandboxSession } = await import("@/lib/server/sandbox");
    const sb = await sandboxSession(c.s, c.k, c.p);
    if (!sb) return null;
    const me = sb.personas.find((x) => x.key === sb.persona);
    if (!me) return null;
    return {
      token: sb.token,
      info: {
        authenticated: true,
        name: me.name,
        title: me.title,
        role: me.role,
        tenant: sb.organisation,
        actorId: me.actorId,
        demo: true,
        directory: sb.directory,
        harness: true,
        sandbox: { id: c.s, organisation: sb.organisation, expiresAt: sb.expiresAt, persona: sb.persona, personas: sb.personas },
      },
    };
  }
  if (c.p) {
    const file = loadPersonaFile();
    const me = file?.personas.find((x) => x.key === c.p);
    if (!file || !me) return null;
    const directory: Record<string, string> = { ...(file.directory ?? {}) };
    for (const x of file.personas) {
      if (x.tenant === me.tenant) directory[x.actorId] = x.name;
    }
    return {
      token: me.token,
      info: {
        authenticated: true,
        name: me.name,
        title: me.title,
        role: me.role,
        tenant: me.tenant,
        actorId: me.actorId,
        demo: true,
        directory,
        harness: me.tenant === "A" && harnessBase() !== null,
      },
    };
  }
  if (c.t) {
    return {
      token: c.t,
      info: {
        authenticated: true,
        name: subjectOf(c.t),
        demo: false,
        directory: {},
        harness: false,
      },
    };
  }
  return null;
}
