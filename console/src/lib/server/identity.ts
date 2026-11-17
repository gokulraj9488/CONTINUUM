import crypto from "node:crypto";
import { apiBase } from "@/lib/server/session";

/**
 * The console's server-side client for CONTINUUM product identity (/api/v1/identity). Every call
 * carries the console key (CONSOLE_IDENTITY_KEY), which the API requires for identity endpoints, and
 * the person's session token, which lives only in the httpOnly cookie and on this server. Nothing
 * here reaches page scripts.
 *
 * Product sign-in is on only with CONSOLE_PRODUCT=on. The public reviewer demonstration never turns
 * it on: the demo host offers no registration, no sign-in and no AI provider settings.
 */

export function productEnabled(): boolean {
  return process.env.CONSOLE_PRODUCT === "on" && !!process.env.CONSOLE_IDENTITY_KEY;
}

export type Membership = {
  membershipId: string;
  tenantId: string;
  slug: string;
  organisationName: string;
  productRole: string;
  status: string;
};

export type Me = {
  userId: string;
  email: string;
  displayName: string;
  platformAdmin: boolean;
  mfaEnabled: boolean;
  mfaRequired: boolean;
  mfaSatisfied: boolean;
  sessionId: string;
  sessionExpiresAt: string;
  memberships: Membership[];
};

export class IdentityError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    detail: string,
  ) {
    super(detail);
  }
}

type Opts = { method?: "GET" | "POST"; session?: string; body?: unknown; address?: string; agent?: string };

export async function identity<T>(path: string, opts: Opts = {}): Promise<T> {
  const headers: Record<string, string> = {
    Accept: "application/json",
    "X-Continuum-Console-Key": process.env.CONSOLE_IDENTITY_KEY ?? "",
  };
  if (opts.session) headers["X-Continuum-Session"] = opts.session;
  if (opts.address) headers["X-Continuum-Client-Address"] = opts.address.slice(0, 64);
  if (opts.agent) headers["X-Continuum-Client-Agent"] = opts.agent.slice(0, 300);
  const method = opts.method ?? (opts.body === undefined ? "GET" : "POST");
  if (method === "POST") headers["Content-Type"] = "application/json";
  let res: Response;
  try {
    res = await fetch(`${apiBase()}/api/v1/identity${path}`, {
      method,
      headers,
      body: method === "POST" ? JSON.stringify(opts.body ?? {}) : undefined,
      cache: "no-store",
      signal: AbortSignal.timeout(20_000),
    });
  } catch {
    throw new IdentityError(502, "BACKEND_UNAVAILABLE", "The CONTINUUM API cannot be reached");
  }
  const text = await res.text();
  let json: Record<string, unknown> | undefined;
  try {
    json = text ? (JSON.parse(text) as Record<string, unknown>) : undefined;
  } catch {
    json = undefined;
  }
  if (!res.ok) {
    throw new IdentityError(
      res.status,
      typeof json?.code === "string" ? json.code : `HTTP_${res.status}`,
      typeof json?.detail === "string" ? json.detail : "The request was refused",
    );
  }
  return json as T;
}

/** Access tokens per (session, membership), reused until a minute before they expire. */
const tokens = new Map<string, { token: string; expiresAt: number }>();

function sessionKey(session: string): string {
  return crypto.createHash("sha256").update(session).digest("base64url");
}

function key(session: string, membership: string): string {
  return sessionKey(session) + ":" + membership;
}

export async function accessToken(session: string, membershipId: string): Promise<string> {
  const k = key(session, membershipId);
  const hit = tokens.get(k);
  if (hit && hit.expiresAt - Date.now() > 60_000) return hit.token;
  const t = await identity<{ accessToken: string; expiresAt: string }>("/token", {
    session,
    body: { membershipId },
  });
  tokens.set(k, { token: t.accessToken, expiresAt: Date.parse(t.expiresAt) });
  if (tokens.size > 5000) {
    const now = Date.now();
    for (const [kk, v] of tokens) if (v.expiresAt < now) tokens.delete(kk);
  }
  return t.accessToken;
}

export function forgetTokens(session: string): void {
  const prefix = sessionKey(session) + ":";
  for (const k of [...tokens.keys()]) {
    if (k.startsWith(prefix)) tokens.delete(k);
  }
}

/** The person's address as the console's proxy reported it (first X-Forwarded-For entry). */
export function clientAddress(h: Headers): string {
  return (h.get("x-forwarded-for") ?? "").split(",")[0].trim() || "local";
}
