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

export function harnessBase(): string | null {
  return process.env.CONSOLE_HARNESS_URL ?? loadPersonaFile()?.harnessUrl ?? null;
}

export type CookieValue = { p?: string; t?: string };

export function encodeCookie(v: CookieValue): string {
  return Buffer.from(JSON.stringify(v), "utf8").toString("base64url");
}

export function decodeCookie(raw?: string | null): CookieValue | null {
  if (!raw) return null;
  try {
    const v = JSON.parse(Buffer.from(raw, "base64url").toString("utf8")) as CookieValue;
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

export function resolveSession(raw?: string | null): ResolvedSession | null {
  const c = decodeCookie(raw);
  if (!c) return null;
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
