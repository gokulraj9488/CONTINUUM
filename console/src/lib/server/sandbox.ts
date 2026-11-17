import { apiBase } from "@/lib/server/session";
import type { SandboxPersona } from "@/lib/types";

/**
 * The self-service demonstration (docs/DEMO_GUIDE.md). A visitor who starts the demonstration gets a
 * sandbox from the CONTINUUM API: a new, fictional organisation of their own, seeded with the
 * signature scenario. The console keeps the sandbox identifier and its secret in the visitor's
 * signed, httpOnly cookie, and exchanges them with the API for a short-lived token of one of the
 * sandbox's predefined people. Tokens stay on this server (cached until shortly before they expire)
 * and never reach page scripts. The API decides everything: roles, separation of duty, tenant
 * isolation.
 */

export type SandboxSession = {
  token: string;
  expiresAt: string;
  organisation: string;
  persona: string;
  personas: SandboxPersona[];
  directory: Record<string, string>;
};

export type CreatedSandbox = {
  sandboxId: string;
  secret: string;
  expiresAt: string;
  organisation: string;
  personas: SandboxPersona[];
};

const cache = new Map<string, { at: number; value: SandboxSession }>();
const CACHE_MS = 5 * 60 * 1000;

/** Public demonstration on (default) or off (CONSOLE_PUBLIC_DEMO=off). */
export function publicDemoEnabled(): boolean {
  return process.env.CONSOLE_PUBLIC_DEMO !== "off";
}

export class SandboxError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}

async function problemOf(res: Response): Promise<SandboxError> {
  const body = (await res.json().catch(() => ({}))) as { code?: string; detail?: string };
  if (res.status === 401 || (res.status === 404 && !body.code)) {
    return new SandboxError(503, "DEMO_UNAVAILABLE", "The demonstration is not available on this installation");
  }
  return new SandboxError(res.status, body.code ?? "DEMO_ERROR", body.detail ?? "The demonstration could not be started");
}

export async function createSandbox(): Promise<CreatedSandbox> {
  let res: Response;
  try {
    res = await fetch(`${apiBase()}/api/v1/demo/sandboxes`, {
      method: "POST",
      headers: { Accept: "application/json", "Content-Type": "application/json" },
      body: "{}",
      signal: AbortSignal.timeout(120_000),
      cache: "no-store",
    });
  } catch {
    throw new SandboxError(502, "BACKEND_UNAVAILABLE", "The CONTINUUM API cannot be reached");
  }
  if (res.status !== 201) throw await problemOf(res);
  return (await res.json()) as CreatedSandbox;
}

/** The token and description of one persona of a sandbox, or null when the sandbox has ended. */
export async function sandboxSession(id: string, secret: string, persona: string): Promise<SandboxSession | null> {
  const key = `${id}:${persona}:${secret.slice(0, 8)}`;
  const hit = cache.get(key);
  const now = Date.now();
  if (hit && now - hit.at < CACHE_MS && Date.parse(hit.value.expiresAt) > now + 60_000) return hit.value;
  let res: Response;
  try {
    res = await fetch(`${apiBase()}/api/v1/demo/sandboxes/${encodeURIComponent(id)}/token`, {
      method: "POST",
      headers: { Accept: "application/json", "Content-Type": "application/json" },
      body: JSON.stringify({ secret, persona }),
      signal: AbortSignal.timeout(15_000),
      cache: "no-store",
    });
  } catch {
    return null;
  }
  if (res.status !== 200) {
    cache.delete(key);
    return null;
  }
  const value = (await res.json()) as SandboxSession;
  cache.set(key, { at: now, value });
  if (cache.size > 5000) {
    for (const [k, v] of cache) if (now - v.at > CACHE_MS) cache.delete(k);
  }
  return value;
}

/** A small per-address limit on starting sandboxes, on top of the API's own limits. */
const starts = new Map<string, number[]>();
export function allowStart(address: string, perHour = Number(process.env.CONSOLE_DEMO_STARTS_PER_HOUR ?? 6)): boolean {
  const now = Date.now();
  const recent = (starts.get(address) ?? []).filter((t) => now - t < 3_600_000);
  if (recent.length >= perHour) {
    starts.set(address, recent);
    return false;
  }
  recent.push(now);
  starts.set(address, recent);
  if (starts.size > 10_000) starts.clear();
  return true;
}
