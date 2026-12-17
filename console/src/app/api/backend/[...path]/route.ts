import { NextRequest, NextResponse } from "next/server";
import { isAllowed } from "@/lib/proxy-policy";
import { COOKIE, apiBase, gatewayHeaders, resolveSession, type ResolvedSession } from "@/lib/server/session";
import { IdentityError, identityProblem } from "@/lib/server/identity";
import { failureBody, gatewayFailure, parseJson, upstreamFailure } from "@/lib/server/upstream";

export const dynamic = "force-dynamic";

const TIMEOUT_MS = 30_000;

function problem(status: number, code: string, detail: string) {
  return NextResponse.json({ status, code, title: code, detail }, { status });
}

/**
 * A thin, allow-listed pass-through to the CONTINUUM REST API. It adds the caller's bearer token
 * (which never reaches the browser) and returns the backend's answer, status and body unchanged, so
 * a refusal by the backend (401, 403, 404, 409, 422) is shown to the person exactly as given. It
 * contains no business logic and decides nothing about who may do what. The one answer it replaces is a
 * 502, 503 or 504 that the hosting platform gave in the API's place: that page is not the API's.
 */
async function forward(request: NextRequest, ctx: { params: Promise<{ path: string[] }> }) {
  const { path } = await ctx.params;
  const apiPath = "/" + path.join("/");
  const method = request.method.toUpperCase();

  if (!isAllowed(method, apiPath)) {
    return problem(404, "PROXY_PATH_NOT_ALLOWED", "The console does not forward this request");
  }
  if (method !== "GET") {
    // Same-site cookie plus a custom header: a cross-site page cannot make this call.
    if (request.headers.get("x-continuum-console") !== "1") {
      return problem(403, "CSRF_HEADER_MISSING", "Missing console header");
    }
    const origin = request.headers.get("origin");
    if (origin && new URL(origin).host !== request.headers.get("host")) {
      return problem(403, "CROSS_ORIGIN", "Cross-origin calls are not accepted");
    }
  }
  let session: ResolvedSession | null;
  try {
    session = await resolveSession(request.cookies.get(COOKIE)?.value);
  } catch (e) {
    // The session could not be checked; that is not the same as being signed out.
    if (e instanceof IdentityError) return identityProblem(e);
    throw e;
  }
  if (!session || !session.token) {
    return problem(401, "NOT_SIGNED_IN", "Sign in to continue");
  }

  const url = `${apiBase()}${apiPath}${request.nextUrl.search}`;
  const init: RequestInit = {
    method,
    headers: {
      ...gatewayHeaders(),
      Authorization: `Bearer ${session.token}`,
      Accept: "application/json",
      ...(method === "POST" || method === "PUT" ? { "Content-Type": "application/json" } : {}),
    },
    body: method === "POST" || method === "PUT" ? await request.text() : undefined,
    signal: AbortSignal.timeout(TIMEOUT_MS),
    cache: "no-store",
  };
  const startedAt = Date.now();
  try {
    const upstream = await fetch(url, init);
    // A 204, 205 or 304 answer has no body; the Response constructor refuses one, even an empty one.
    const empty = upstream.status === 204 || upstream.status === 205 || upstream.status === 304;
    const text = empty ? null : await upstream.text();
    if (upstream.status >= 502 && upstream.status <= 504) {
      const g = gatewayFailure(upstream.status, parseJson(text), { method, path: apiPath, timeoutMs: TIMEOUT_MS, startedAt });
      if (g) return NextResponse.json(failureBody(g), { status: g.status });
    }
    return new NextResponse(text, {
      status: upstream.status,
      headers: {
        "Content-Type": upstream.headers.get("content-type") ?? "application/json",
        "Cache-Control": "no-store",
      },
    });
  } catch (e) {
    const f = upstreamFailure(e, { method, path: apiPath, timeoutMs: TIMEOUT_MS, startedAt });
    return NextResponse.json(failureBody(f), { status: f.status });
  }
}

export const GET = forward;
export const POST = forward;
export const PUT = forward;
