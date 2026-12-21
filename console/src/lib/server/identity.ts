import crypto from "node:crypto";
import { NextResponse } from "next/server";
import { apiBase, gatewayHeaders } from "@/lib/server/session";
import { failureBody, gatewayFailure, parseJson, upstreamFailure } from "@/lib/server/upstream";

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
    /** No answer arrived and the change may still have been made. */
    readonly outcomeUnknown = false,
  ) {
    super(detail);
  }
}

/** The limit for identity calls, which normally take well under a second. */
export const IDENTITY_TIMEOUT_MS = 20_000;

/**
 * Creating an organisation sets up a tenant over a database connection of its own, so it may take
 * longer than any other identity call. The API bounds its own steps below this.
 */
export const ORGANISATION_CREATE_TIMEOUT_MS = 90_000;

/** The answer for a failed identity call, in the API's error shape. */
export function identityProblem(e: IdentityError): NextResponse {
  return NextResponse.json(
    failureBody({ status: e.status, code: e.code, detail: e.message, outcomeUnknown: e.outcomeUnknown }),
    { status: e.status },
  );
}

type Opts = {
  method?: "GET" | "POST";
  session?: string;
  body?: unknown;
  address?: string;
  agent?: string;
  timeoutMs?: number;
  /** False for a POST that changes nothing a person would need to check after a timeout. */
  changes?: boolean;
};

export async function identity<T>(path: string, opts: Opts = {}): Promise<T> {
  const headers: Record<string, string> = {
    ...gatewayHeaders(),
    Accept: "application/json",
    "X-Continuum-Console-Key": process.env.CONSOLE_IDENTITY_KEY ?? "",
  };
  if (opts.session) headers["X-Continuum-Session"] = opts.session;
  if (opts.address) headers["X-Continuum-Client-Address"] = opts.address.slice(0, 64);
  if (opts.agent) headers["X-Continuum-Client-Agent"] = opts.agent.slice(0, 300);
  const method = opts.method ?? (opts.body === undefined ? "GET" : "POST");
  if (method === "POST") headers["Content-Type"] = "application/json";
  const timeoutMs = opts.timeoutMs ?? IDENTITY_TIMEOUT_MS;
  const startedAt = Date.now();
  let res: Response;
  let text: string;
  try {
    res = await fetch(`${apiBase()}/api/v1/identity${path}`, {
      method,
      headers,
      body: method === "POST" ? JSON.stringify(opts.body ?? {}) : undefined,
      cache: "no-store",
      signal: AbortSignal.timeout(timeoutMs),
    });
    text = await res.text();
  } catch (e) {
    const f = upstreamFailure(e, { method, path: `/api/v1/identity${path}`, timeoutMs, startedAt, changes: opts.changes });
    throw new IdentityError(f.status, f.code, f.detail, f.outcomeUnknown);
  }
  const json = parseJson(text) as Record<string, unknown> | undefined;
  if (!res.ok) {
    const g = gatewayFailure(res.status, json, { method, path: `/api/v1/identity${path}`, timeoutMs, startedAt, changes: opts.changes });
    if (g) throw new IdentityError(g.status, g.code, g.detail, g.outcomeUnknown);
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

/**
 * Token requests in flight, per (session, membership). A page opens with several calls at once, each
 * of which needs the token; without this every one of them that meets an empty cache asks the API
 * for its own token, and then, because the token differs, for its own organisation view as well.
 */
const minting = new Map<string, Promise<string>>();

export function accessToken(session: string, membershipId: string): Promise<string> {
  const k = key(session, membershipId);
  const hit = tokens.get(k);
  if (hit && hit.expiresAt - Date.now() > 60_000) return Promise.resolve(hit.token);
  const pending = minting.get(k);
  if (pending) return pending;
  const request = (async () => {
    const t = await identity<{ accessToken: string; expiresAt: string }>("/token", {
      session,
      body: { membershipId },
      changes: false,
    });
    tokens.set(k, { token: t.accessToken, expiresAt: Date.parse(t.expiresAt) });
    if (tokens.size > 5000) {
      const now = Date.now();
      for (const [kk, v] of tokens) if (v.expiresAt < now) tokens.delete(kk);
    }
    return t.accessToken;
  })().finally(() => minting.delete(k));
  minting.set(k, request);
  return request;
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
