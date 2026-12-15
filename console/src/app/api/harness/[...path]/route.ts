import { NextRequest, NextResponse } from "next/server";
import { COOKIE, apiBase, gatewayHeaders, harnessBase, resolveSession, type ResolvedSession } from "@/lib/server/session";
import { IdentityError, identityProblem } from "@/lib/server/identity";
import { failureBody, upstreamFailure } from "@/lib/server/upstream";

export const dynamic = "force-dynamic";

const TIMEOUT_MS = 10_000;
const HARNESS = { name: "The demonstration harness", prefix: "HARNESS" };

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/**
 * Demo harness only. In the product the identity provider is an external system that an
 * administrator changes. In the demonstration environment a person can play that administrator:
 * list the synthetic provider's accounts, disable one (CONTINUUM is not told and learns the state
 * only by reading it back during verification) or enable one again (reported to CONTINUUM as the
 * provider's webhook would, so a recurrence can be shown). It exists only for demo
 * sign-ins: in a self-service demonstration sandbox it calls the API's demonstration endpoints with
 * the visitor's token (which act on that sandbox's provider only); with the local sign-in file it
 * calls the harness URL the environment publishes.
 */
async function forward(request: NextRequest, ctx: { params: Promise<{ path: string[] }> }) {
  const { path } = await ctx.params;
  const rel = path.join("/");
  const method = request.method.toUpperCase();
  let session: ResolvedSession | null;
  try {
    session = await resolveSession(request.cookies.get(COOKIE)?.value);
  } catch (e) {
    if (e instanceof IdentityError) return identityProblem(e);
    throw e;
  }
  const sandbox = !!session?.info.sandbox;
  const base = sandbox ? `${apiBase()}/api/v1/demo` : harnessBase();
  if (!session || !session.info.harness || !base) {
    return problem(404, "HARNESS_NOT_AVAILABLE", "No demonstration harness for this session");
  }
  const listing = method === "GET" && rel === "idp/accounts";
  const disabling = method === "POST" && /^idp\/accounts\/[a-z0-9-]+\/(disable|enable)$/.test(rel);
  // The guided tour's controlled organisational change: only in a self-service sandbox, where the
  // backend publishes a revised synthetic HR export as the signed-in person.
  const orgChange = sandbox && method === "POST" && (rel === "org-change" || rel === "identity-change");
  if (!listing && !disabling && !orgChange) {
    return problem(404, "HARNESS_PATH_NOT_ALLOWED", "Not available");
  }
  if ((disabling || orgChange) && request.headers.get("x-continuum-console") !== "1") {
    return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
  }
  const startedAt = Date.now();
  try {
    const r = await fetch(sandbox ? `${base}/${rel}` : `${base}/harness/${rel}`, {
      method,
      headers: sandbox ? { ...gatewayHeaders(), Authorization: `Bearer ${session.token}`, Accept: "application/json" } : undefined,
      signal: AbortSignal.timeout(TIMEOUT_MS),
      cache: "no-store",
    });
    return new NextResponse(await r.text(), {
      status: r.status,
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
    });
  } catch (e) {
    const f = upstreamFailure(e, { method, path: `/${rel}`, timeoutMs: TIMEOUT_MS, startedAt, service: HARNESS });
    return NextResponse.json(failureBody(f), { status: f.status });
  }
}

export const GET = forward;
export const POST = forward;
